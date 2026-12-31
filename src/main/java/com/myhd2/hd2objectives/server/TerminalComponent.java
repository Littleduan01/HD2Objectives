package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveTimelines;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The terminal upload slice.
 *
 * <p>Flow: approach → interact → ACTIVE → upload → guard → verify → complete. Every step is
 * server-side; the client's only contribution is {@code ENGAGE}, {@code CONFIRM} and
 * {@code ABORT}.
 *
 * <p><b>Leaving pauses, it does not reset</b> (section 20). Implemented by simply not calling the
 * timeline's hold accumulator: the step's held-tick counter stops where it was and resumes when a
 * legal participant returns. There is no "subtract" path anywhere in this class, which is what
 * makes the self-test's {@code negativeProgress == 0} assertion structural rather than lucky.
 *
 * <p><b>Multiplayer does not stack</b> (section 20). The rule is "at least one legal player in
 * range", so the accumulation call takes the participant <i>count</i> only to decide
 * {@code > 0} — passing two players does not advance the bar twice. The count is still carried into
 * the HUD so a player can see they are not alone.
 *
 * <p><b>Why the progress rate is pre-computed.</b> The definition states {@code uploadSeconds}; the
 * loader converts it to a per-tick rate once, at load time. Dividing inside the tick loop would put
 * a division (and a potential division by zero from a hand-edited file) on the server thread.
 */
public final class TerminalComponent implements ObjectiveComponent {

    /** Players are re-checked against the interaction radius this often, not every tick. */
    public static final int RANGE_CHECK_INTERVAL_TICKS = 5;

    private final InteractionSessions sessions = new InteractionSessions();



    public InteractionSessions sessions() {
        return sessions;
    }

    @Override
    public boolean wantsInteractionSessions() {
        return true;
    }

    @Override
    public void onCreated(ObjectiveInstance instance, MissionObjectiveDirector director) {
        // The console starts dark and only lights once the objective is actually started.
        instance.progress().set(0.0);
        instance.putRuntimeText("terminal.entryStep", instance.timeline().currentId());
    }

    @Override
    public void onStructureSync(ObjectiveInstance instance, MissionObjectiveDirector director) {
        // Section 48's "simple screen / light state". Without this the console is placed once and
        // its display fields never move again.
        director.syncStructure(instance);
    }

    @Override
    public void onActivated(ObjectiveInstance instance, MissionObjectiveDirector director) {
        instance.timeline().jumpTo("connecting");
        director.reportStepChange(instance, "idle", "connecting");
    }

    @Override
    public void tick(ObjectiveInstance instance, MissionObjectiveDirector director,
                     List<UUID> players, int tick) {
        if (ObjectiveComponent.finished(instance)) {
            sessions.closeAll(instance.instanceId());
            return;
        }
        ObjectiveTypeConfig.TerminalConfig config = instance.definition().terminal();
        int anchorX = instance.anchorX();
        int anchorY = instance.anchorY();
        int anchorZ = instance.anchorZ();

        // Two radii, two questions. `activationRadius` decides whether this objective is offered at
        // all; `interactionRadius` decides who can operate it. They are separate because walking
        // past a terminal should make it appear on the HUD without making it start uploading.
        List<UUID> nearbyForActivation = new ArrayList<>(2);
        List<UUID> eligibleInRange = new ArrayList<>(2);
        double interactionSq = config.interactionRadius() * config.interactionRadius();
        double activationSq = instance.definition().activationRadius()
                * instance.definition().activationRadius();
        for (UUID playerId : players) {
            double[] position = directorPosition(director, playerId);
            if (position == null) {
                continue;
            }
            double d2 = squared(anchorX, anchorY, anchorZ, position);
            if (d2 <= activationSq) {
                nearbyForActivation.add(playerId);
            }
            if (d2 <= interactionSq) {
                eligibleInRange.add(playerId);
            }
        }

        if (instance.state() == ObjectiveState.DORMANT && !nearbyForActivation.isEmpty()) {
            director.offer(instance);
        }
        if (instance.state() == ObjectiveState.AVAILABLE && !nearbyForActivation.isEmpty()) {
            // Section 20/51 B1: "approach activates". The objective starts when a player arrives
            // rather than waiting for a button, because the terminal's own interact is what proves
            // they are standing at it and a two-step "arrive then press" reads as a dead block.
            //
            // <b>This used to be gated on `activatedByProximity`, and that gate made the terminal
            // impossible to start.</b> The field was false by default, its only assignment was in
            // `onActivated`, and `onActivated` runs only when the objective has already become
            // active - which is the very thing this branch decides. So the condition was "activate
            // by proximity if it has already been activated by proximity", it never held, and a
            // terminal could only ever be started with the interact key.
            //
            // That was survivable only while the key was bound. The interact key ships UNBOUND, so
            // in the first real play session the terminal showed 0% forever and the player reported
            // exactly that: "the interact key does nothing and the progress never moves". The
            // symptom was a keybinding complaint; the cause was this line.
            //
            // What the flag was probably for: distinguishing "activated by a player standing here"
            // from "activated by a command". That distinction is not needed - a proximity
            // activation IS a player standing here, and the debug path has its own entry point.
            director.activate(instance, nearbyForActivation.get(0));
        }

        // Sessions: refresh the ones still in range, then prune. Pruning is the only place a
        // session is dropped, so nothing can leak past a logout, a death or a walk-away.
        for (UUID playerId : eligibleInRange) {
            sessions.touch(playerId, tick);
        }
        sessions.prune(tick, eligibleInRange::contains);

        boolean holding = !eligibleInRange.isEmpty() && !sessions.isEmpty();
        String before = instance.timeline().currentId();
        ObjectiveTypeConfig.TerminalConfig effective = config;

        if (holding) {
            // The step's own hold. A zero-hold step (IDLE, DONE) advances immediately; CONNECTING,
            // UPLOADING and VERIFYING consume ticks.
            instance.timeline().advance(1, true);
            if ("uploading".equals(instance.timeline().currentId())) {
                double rate = effective.progressRatePerTick();
                // The participant count is passed through but only its positivity is used, which is
                // the "multiplayer does not stack" rule: two operators do not upload twice as fast.
                int participants = effective.playersStackProgress()
                        ? eligibleInRange.size() : 1;
                instance.progress().accumulate(participants, rate, 1);
                publishUploadProgress(eligibleInRange, instance, tick);
            }
        } else if (!effective.pauseWhenEmpty()) {
            // A deliberately harsher variant a definition may opt into. The default is pause.
            //
            // Implemented as "do not advance" rather than as "subtract": the work order requires
            // pause-not-reset, and a definition that opts out of pausing still must not produce
            // negative progress.
            instance.timeline().advance(0, false);
        }
        boolean uploadingNow = holding
                && "uploading".equals(instance.timeline().currentId());
        if (uploadingNow) {
            uploadWasRunning.add(instance.instanceId());
        } else if (uploadWasRunning.contains(instance.instanceId())) {
            // The bar stops here: the player walked out of range, aborted, finished, or the step
            // moved on. `eligibleInRange` is deliberately not the list used — the player who stopped
            // the upload is usually the one who just left the radius, so they are exactly the person
            // missing from it. Publishing to everyone still nearby is cheap and clears the common
            // case; a player who left sees a stale bar until their next tracker update, which is the
            // smaller of the two failures.
            clearUploadProgress(instance.instanceId(), new ArrayList<>(eligibleInRange));
        }

        String after = instance.timeline().currentId();
        if (!before.equals(after)) {
            director.reportStepChange(instance, before, after);
        }
        if ("done".equals(after) && instance.progress().isFull()) {
            director.reportProgress(instance, true);
        } else if (holding && instance.timeline().heldTicks() % RANGE_CHECK_INTERVAL_TICKS == 0) {
            director.reportProgress(instance, false);
        }
    }

    private static double[] directorPosition(MissionObjectiveDirector director, UUID playerId) {
        // Routed through a small helper so the component never holds a world reference; the
        // director owns that.
        return director.playerPositionFor(playerId);
    }

    private static double squared(int x, int y, int z, double[] position) {
        double dx = x - position[0];
        double dy = y - position[1];
        double dz = z - position[2];
        return dx * dx + dy * dy + dz * dz;
    }

    @Override
    public boolean onPlayerAction(ObjectiveInstance instance, MissionObjectiveDirector director,
                                  UUID playerId, ObjectiveActionType action, float value,
                                  int tick) {
        if (ObjectiveComponent.finished(instance)) {
            return false;
        }
        switch (action) {
            case ENGAGE -> {
                boolean opened = sessions.open(playerId, instance.instanceId(), tick, false);
                if (opened && instance.state() == ObjectiveState.AVAILABLE) {
                    director.activate(instance, playerId);
                }
                return opened;
            }
            case CONFIRM -> {
                // Section 15: CONFIRM does not assert completion. It ends the session, and the
                // objective's own rule decides whether anything was achieved.
                boolean closed = sessions.close(playerId);
                director.reportProgress(instance, true);
                return closed;
            }
            case ABORT -> {
                return sessions.close(playerId);
            }
            default -> {
                return false;
            }
        }
    }

    @Override
    public void onPlayerGone(ObjectiveInstance instance, MissionObjectiveDirector director,
                             UUID playerId) {
        // Section 43: death, logout and dimension change clear the session and nothing else. The
        // objective keeps its progress.
        sessions.close(playerId);
        director.reportProgress(instance, true);
    }

    @Override
    public boolean onStructureBlockBroken(ObjectiveInstance instance,
                                          MissionObjectiveDirector director, UUID playerId,
                                          int x, int y, int z, int tick) {
        if (instance.definition().failureRule()
                != com.myhd2.hd2objectives.core.FailureRule.STRUCTURE_DESTROYED) {
            return false;
        }
        // Only a break at the objective's own anchor counts: the structure is one block, and a
        // nearby decorative block of the same type must not fail somebody else's objective.
        if (x != instance.anchorX() || y != instance.anchorY() || z != instance.anchorZ()) {
            return false;
        }
        return director.fail(instance, com.myhd2.hd2objectives.core.ObjectiveConclusion
                .STRUCTURE_DESTROYED);
    }

    @Override
    public void onRelease(ObjectiveInstance instance, MissionObjectiveDirector director) {
        sessions.clear();
    }

    @Override
    public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance instance,
                                               MissionObjectiveDirector director, double[] viewer,
                                               boolean inRange, boolean canInteract) {
        return ObjectiveUiSupport.entry(instance, director, viewer, inRange, canInteract,
                currentStepLabel(instance), 0, sessions.sessionCount() > 1,
                instance.guardState().anyFired(), describeExtra(instance));
    }

    private String describeExtra(ObjectiveInstance instance) {
        int operators = sessions.sessionCount();
        return operators == 0 ? "" : operators + " operator" + (operators == 1 ? "" : "s");
    }

    @Override
    public String debugDescribe(ObjectiveInstance instance) {
        return "terminal upload=" + instance.progress().describe()
                + " step=" + instance.timeline().describe()
                + " held=" + instance.timeline().heldTicks() + " | " + sessions.describe();
    }

    /** Seconds remaining at the current rate, for the HUD's ETA. */
    public int secondsRemaining(ObjectiveInstance instance) {
        int ticks = instance.progress().ticksToFill(
                instance.definition().terminal().progressRatePerTick());
        return (int) Math.ceil(ticks / (double) ObjectiveTimelines.TICKS_PER_SECOND);
    }

    /**
     * The upload's progress, every {@value #PROGRESS_PUBLISH_INTERVAL_TICKS} ticks, so the stratagem
     * bar can draw it in place of the input code — which is what the player sees in HD2 while an
     * upload runs.
     *
     * <p><b>Why throttled, and why not on the loadout payload.</b> The loadout is sent when it changes
     * and its cooldowns count down on the client, which is how this project avoids per-tick sync. A
     * progress fraction cannot work that way: it is driven by whether the player is standing still at
     * the terminal, so the client cannot extrapolate it. Sending it every tick would be the per-tick
     * sync the work order forbids, and a bar that moves in whole percent is indistinguishable from one
     * that moves every tick — so it goes out twice a second, which is enough for a smooth bar and
     * costs 40 packets over a 20-second upload.
     *
     * <p><b>Only to players in range.</b> {@code eligibleInRange} is the same list the upload rate
     * already uses, so the bar appears for exactly the players whose presence is keeping the upload
     * alive. Someone watching from outside sees nothing rather than a bar they cannot affect.
     */
    private static void publishUploadProgress(List<UUID> eligibleInRange, ObjectiveInstance instance,
                                              int tick) {
        if (tick % PROGRESS_PUBLISH_INTERVAL_TICKS != 0 || eligibleInRange.isEmpty()) {
            return;
        }
        float ratio = (float) instance.progress().ratio();
        // NOT logged, and that is a deliberate cost rather than an oversight.
        //
        // A log line here would be genuinely useful: without it the progress bar is the one part of
        // this feature with no server-side evidence, so "the player sees no bar" cannot be told apart
        // from "the packet never left". But `org.slf4j.LoggerFactory` is not on this module's test
        // classpath either — the tests are pure JDK — and reaching for it here produced exactly the
        // same NoClassDefFoundError that the NeoForge call did, four tests deep.
        //
        // The two ways out are to make the sink log on the far side (where the logger is reachable),
        // or to verify the bar live. Both are real options; neither is worth doing in the middle of a
        // live test session, and adding a dependency to the test classpath to support a diagnostic
        // would weaken the constraint that makes the rest of this file verifiable offline.
        StratagemProgressSink.current().publish(instance.instanceId(), UPLOAD_STRATAGEM_ID_STRING,
                List.copyOf(eligibleInRange), ratio, true);
    }

    /**
     * Uploads that were running on the previous tick, so the bar can be cleared exactly once.
     *
     * <p>A flag rather than a player list on purpose: the player who needs the {@code false} is one
     * who was told {@code true}, and at the moment the upload stops they may have just walked out of
     * range — which is the common case, since leaving is what stops it. Keyed by instance and removed
     * on the stop, so it holds at most one entry per live terminal.
     */
    private final java.util.Set<UUID> uploadWasRunning = new java.util.HashSet<>();

    /**
     * Clears the bar for the players who were watching it.
     *
     * <p>Without this the bar would freeze at whatever fraction it last reported and never clear,
     * because nothing else publishes a {@code false} for this stratagem — and a progress bar that
     * never finishes looks like an upload that is still running, which is worse than no bar.
     */
    private void clearUploadProgress(UUID instanceId, List<UUID> watchers) {
        StratagemProgressSink.current().publish(instanceId, UPLOAD_STRATAGEM_ID_STRING,
                List.copyOf(watchers), 0.0F, false);
        uploadWasRunning.remove(instanceId);
    }

    /**
     * How often the upload's progress goes to the clients, in ticks.
     *
     * <p>Ten ticks is half a second: fine enough that a 40-second bar advances smoothly, coarse enough
     * that the traffic is 2 packets a second rather than 20.
     */
    private static final int PROGRESS_PUBLISH_INTERVAL_TICKS = 10;

    /**
     * The stratagem that operates a terminal.
     *
     * <p>Stated once, here, as the pair to the publish in
     * {@code ObjectiveBroadcaster.publishStratagemAvailability}. HD2Weapons cannot derive it — the
     * mapping is a property of this objective type — so both publishers name it explicitly, and it is
     * deliberately not a switch that grows with each new objective.
     */
    private static final String UPLOAD_STRATAGEM_ID_STRING = "hd2weapons:data_upload";
}
