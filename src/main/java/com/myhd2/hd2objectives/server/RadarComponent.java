package com.myhd2.hd2objectives.server;

import com.myhd2.hd2objectives.core.AngleMath;
import com.myhd2.hd2objectives.core.ObjectiveActionType;
import com.myhd2.hd2objectives.core.ObjectiveInstance;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveTypeConfig;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;
import com.myhd2.hd2objectives.core.RadarAlignment;
import com.myhd2.hd2objectives.core.RateLimiter;

import java.util.List;
import java.util.UUID;

/**
 * The radar station slice.
 *
 * <p>Flow: operator locks on → adjusts azimuth and elevation → enters the tolerance window → holds
 * it → links. The dish's whole mechanical state is {@link RadarAlignment}, which is pure JDK and
 * therefore simulated; this class is the part that needs the world: who is allowed to touch it and
 * how often.
 *
 * <p><b>The client sends a step, never a position.</b> Section 24 lists exactly what the client may
 * send — "adjust azimuth plus/minus, adjust elevation plus/minus" — and section 15 requires the
 * value to be bounded. So an incoming value is clamped to the definition's {@code maxStepDegrees}
 * <i>before</i> the alignment sees it, and the alignment refuses anything larger than
 * {@code stepDegrees} as well. Two independent bounds, because the first is a policy and the second
 * is an invariant, and a policy that is edited wrongly must not become an exploit.
 *
 * <p><b>The target comes from a provider, not from a Destroyer entity.</b> Section 23 forbids
 * hardcoding 's ship, which does not exist yet. The default provider derives a stable
 * direction from the objective seed; a definition may instead pin a debug vector. When  lands it
 * supplies a real world-space direction through the same one-method seam.
 *
 * <p><b>Single operator.</b> Section 26 asks the first version for one active operator with others
 * observing, and for the lock to be released automatically on death, logout or walking away. The
 * lock lives in {@link InteractionSessions}, whose pruning rule already covers all three.
 */
public final class RadarComponent implements ObjectiveComponent {

    /** The target direction provider (section 23). */
    @FunctionalInterface
    public interface RadarTargetProvider {
        /**
         * @return {@code {azimuthDegrees, elevationDegrees}} the dish should be pointed at
         */
        double[] targetFor(ObjectiveInstance instance);
    }

    private final RadarAlignment alignment;
    private final InteractionSessions sessions = new InteractionSessions();
    private final RateLimiter adjustLimiter;
    private final RadarTargetProvider targetProvider;
    private final double maxStepDegrees;

    private int rejectedAdjusts;
    private int rateLimitedAdjusts;

    public RadarComponent(ObjectiveInstance instance) {
        ObjectiveTypeConfig.RadarConfig config = instance.definition().radar();
        this.alignment = RadarAlignment.forConfig(config);
        this.adjustLimiter = RateLimiter.perSecond(config.adjustsPerSecond());
        this.maxStepDegrees = config.maxStepDegrees();
        this.targetProvider = providerFor(config);
        double[] target = targetProvider.targetFor(instance);
        alignment.setTarget(target[0], target[1]);
        instance.putRuntimeText("radar.targetSource", config.targetSource().name());
    }

    /**
     * Chooses the provider from the definition (section 23).
     *
     * <p>Two implementations and no more. A mission-seed direction is the default because it is
     * reproducible and needs nothing in the world; a debug vector exists because a tester needs to
     * point the dish somewhere specific without waiting for a seed to roll it.
     */
    private static RadarTargetProvider providerFor(ObjectiveTypeConfig.RadarConfig config) {
        return switch (config.targetSource()) {
            case DEBUG_VECTOR -> instance -> new double[] {
                    AngleMath.wrapAzimuth(config.debugTargetAzimuth()),
                    AngleMath.clampElevation(config.debugTargetElevation())};
            case MISSION_SEED -> instance -> AngleMath.deriveDirection(instance.seed(),
                    TARGET_SALT, config.minTargetElevation(), config.maxTargetElevation());
        };
    }

    public RadarAlignment alignment() {
        return alignment;
    }

    public InteractionSessions sessions() {
        return sessions;
    }

    /**
     * True when this player is holding the adjustment wheel right now.
     *
     * <p>The server's own answer to "does WASD move this player", and the same fact the steering
     * authority uses: one session, one operator. It is not a second source of truth — the session
     * store is the only place a hold exists, so every path that drops a session (the key pressed
     * again, walking out of range, death, logout, a dimension change, the objective finishing, the
     * objective being released) drops the hold in the same statement, and none of them can leave a
     * hold behind.
     */
    public boolean holdsControls(UUID playerId) {
        return sessions.holdsControls(playerId);
    }

    public int rejectedAdjusts() {
        return rejectedAdjusts;
    }

    public int rateLimitedAdjusts() {
        return rateLimitedAdjusts;
    }

    @Override
    public boolean wantsInteractionSessions() {
        return true;
    }

    @Override
    public void onStructureSync(ObjectiveInstance instance, MissionObjectiveDirector director) {
        // Section 48's "mechanical rotation driven by azimuth/elevation". Without this the dish is
        // placed at 0/0 and never moves, so every one of section 52's C2-C5 steps looks like nothing
        // happened in the world even though the HUD read-out changes.
        director.syncStructure(instance);
    }

    @Override
    public void onActivated(ObjectiveInstance instance, MissionObjectiveDirector director) {
        instance.timeline().jumpTo("operating");
        director.reportStepChange(instance, "searching", "operating");
        // A radar becomes usable the moment it is approached, so the timeline starts at OPERATING
        // rather than spending a tick in SEARCHING with nothing to do.
    }

    @Override
    public void tick(ObjectiveInstance instance, MissionObjectiveDirector director,
                     List<UUID> players, int tick) {
        if (ObjectiveComponent.finished(instance)) {
            sessions.clear();
            return;
        }
        ObjectiveTypeConfig.RadarConfig config = instance.definition().radar();
        double activationSq = instance.definition().activationRadius()
                * instance.definition().activationRadius();
        double interactionSq = instance.definition().interactionRadius()
                * instance.definition().interactionRadius();
        boolean anyoneNear = false;
        UUID nearest = null;
        double nearestSq = Double.MAX_VALUE;
        java.util.List<UUID> inRange = new java.util.ArrayList<>(2);
        for (UUID playerId : players) {
            double[] position = director.playerPositionFor(playerId);
            if (position == null) {
                continue;
            }
            double d2 = instance.distanceSquaredTo(position[0], position[1], position[2]);
            if (d2 <= activationSq) {
                anyoneNear = true;
                if (d2 < nearestSq) {
                    nearestSq = d2;
                    nearest = playerId;
                }
            }
            if (d2 <= interactionSq) {
                inRange.add(playerId);
            }
        }
        if (instance.state() == ObjectiveState.DORMANT && anyoneNear) {
            director.offer(instance);
        }
        if (instance.state() == ObjectiveState.AVAILABLE && anyoneNear) {
            director.activate(instance, nearest);
        }
        for (UUID playerId : inRange) {
            sessions.touch(playerId, tick);
        }
        // Section 26: the lock is released automatically when its holder dies, logs out or walks
        // away. The pruning predicate is where all three are expressed, and it is the only place a
        // lock can be lost, so a lock cannot leak.
        sessions.prune(tick, playerId -> inRange.contains(playerId)
                && director.isPlayerEligible(playerId));

        // Report the lock to the metrics, read from the session store rather than counted.
        //
        // This line is what makes `gaugesAreZero()` mean something. Before it, `activeOperators` was
        // permanently 0 because the increment/decrement methods had no callers at all, so the A10
        // leak assertion could not fail however badly a lock leaked. Reading the count here - on a
        // tick that already touches the sessions - keeps one source of truth and costs an int store.
        director.metrics().setActiveOperators(sessions.operatorCount());

        // The hold counter advances on server time, not on input: a player who lines the dish up and
        // then sends nothing still links, which is what "hold for N ticks" means.
        boolean wasReady = alignment.isLinkReady();
        boolean completedHold = alignment.tick(1);
        instance.progress().set(Math.round(alignment.signalQuality() * 100.0));
        if (completedHold || (alignment.isAligned() != wasReady)) {
            director.reportProgress(instance, true);
        }
        if (alignment.isLinkReady() && !instance.timeline().atTerminalStep()) {
            String from = instance.timeline().currentId();
            if (!"aligned".equals(from)) {
                instance.timeline().jumpTo("aligned");
                director.reportStepChange(instance, from, "aligned");
            }
            if (!config.requireConfirm()) {
                String before = instance.timeline().currentId();
                instance.timeline().jumpTo("linked");
                director.reportStepChange(instance, before, "linked");
                director.reportProgress(instance, true);
            }
        } else if (!alignment.isAligned() && "aligned".equals(instance.timeline().currentId())) {
            // The operator overshot. The step falls back and the hold resets, which is the
            // behaviour a player who turned the dish away expects - and it is only possible because
            // the radar's progress is DERIVED rather than accumulated.
            String before = instance.timeline().currentId();
            instance.timeline().jumpTo("operating");
            director.reportStepChange(instance, before, "operating");
        }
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
                boolean opened = sessions.open(playerId, instance.instanceId(), tick, true);
                if (opened && instance.state() == ObjectiveState.AVAILABLE) {
                    director.activate(instance, playerId);
                }
                return opened;
            }
            case ADJUST_AZIMUTH, ADJUST_ELEVATION -> {
                ObjectiveTypeConfig.RadarConfig config = instance.definition().radar();
                // Order matters and is deliberate:
                //   1. is this player allowed to hold the controls at all?
                //   2. is the value in range?
                //   3. has the rate limit been exceeded?
                //   4. apply.
                //
                // The range check runs BEFORE the rate limiter, and that ordering was wrong in the
                // first cut. Consuming a token first means a malformed flood and a malformed single
                // packet are indistinguishable from the player's side: an out-of-range value is
                // refused *and* costs the legitimate operator one of their twenty adjustments for
                // that second. A request that cannot possibly be honoured must not be charged for.
                //
                // (The earlier comment here claimed the opposite - that checking the range first
                // would let a flood exhaust a player's window. It cannot: a flood of out-of-range
                // values is rejected by the range check without touching the limiter, so it exhausts
                // nothing.)
                // `holdsControls`, NOT `mayOperate`.
                //
                // The check used to be `mayOperate`, whose "true when nobody holds" leniency existed
                // so the first adjust packet could take the wheel without a separate ENGAGE round
                // trip. That reasoning no longer holds: the client only streams adjustments when its
                // tracker entry says this player already holds the wheel, so the leniency bought
                // nothing and cost the player control of their character.
                //
                // What it cost, in the first live session: a player walked up to the dish and pressed
                // W (their adjustment key). The adjust packet took the lock under the lenient rule,
                // the client mirrored "you are on the wheel", and movement suppression engaged - so
                // the key that had just grabbed the wheel was also the key that could no longer move
                // them. They were stuck standing at the dish with no way to walk away, and the server
                // could not explain it because by then the session had timed out and the lock was
                // gone; only the client's stale copy kept them frozen.
                //
                // Grabbing the wheel is now exclusively the interact key's job. Adjusting requires
                // already holding it, which is also what the user asked for: press the key to take
                // the wheel, steer with the directions, press it again to let go.
                if (!sessions.holdsControls(playerId)) {
                    rejectedAdjusts++;
                    return false;
                }
                if (!Float.isFinite(value) || value == 0.0F) {
                    rejectedAdjusts++;
                    return false;
                }
                if (Math.abs(value) > maxStepDegrees + 1e-9) {
                    // Beyond what the definition declares legal. The payload codec has already
                    // bounded this at MAX_ADJUST_STEP, so reaching here means the definition's own
                    // bound is tighter than the wire bound - which the loader rejects - or a caller
                    // bypassed the codec. Counted, never applied.
                    rejectedAdjusts++;
                    director.metrics().recordInvalidAction();
                    return false;
                }
                if (!adjustLimiter.tryAcquire(tick)) {
                    rateLimitedAdjusts++;
                    director.metrics().recordRateLimited();
                    return false;
                }
                // Quantised to the dish's own step, not passed through raw.
                //
                // This is what makes `stepDegrees` and `maxStepDegrees` consistent instead of
                // contradictory. `maxStepDegrees` is the range the definition declares legal (5.0);
                // `stepDegrees` is how far one packet may actually move the dish (1.5). The first
                // cut handed the raw value to `RadarAlignment.adjust`, which refuses anything above
                // its own step - so every legal-by-definition value between 1.5 and 5.0 was silently
                // rejected, and the declared range was a fiction. Quantising means an honest client
                // that computed a larger step from a laggy frame still moves the dish, and the step
                // size stays the definition's.
                float appliedStep = (float) alignment.stepDegrees();
                float bounded = Math.max(-appliedStep, Math.min(appliedStep, value));
                if (sessions.operatorId() == null) {
                    sessions.open(playerId, instance.instanceId(), tick, true);
                }
                double applied = alignment.adjust(bounded, action == ObjectiveActionType
                        .ADJUST_AZIMUTH);
                if (applied == 0.0) {
                    // Against the mechanical stop: the dish is already at its limit on that axis.
                    // Counted rather than reported as a change, so the HUD does not flicker.
                    rejectedAdjusts++;
                    if (config.requireConfirm()) {
                        return false;
                    }
                    return false;
                }
                // A deliberate adjustment invalidates the hold read-out, so the HUD's percentage
                // always matches the dish's actual attitude rather than the last sampled value.
                instance.progress().set(Math.round(alignment.signalQuality() * 100.0));
                director.reportProgress(instance, true);
                if (config.requireConfirm()) {
                    // With `requireConfirm` the operator must press CONFIRM after the hold; the
                    // step has already reached ALIGNED, and the presence of that flag is what makes
                    // it stop there.
                    return true;
                }
                return true;
            }
            case CONFIRM -> {
                // Same rule as adjusting: confirming the link is an action of the player who is
                // holding the wheel, not of a passer-by who happens to be standing nearby.
                if (!sessions.holdsControls(playerId)) {
                    return false;
                }
                if (!alignment.isLinkReady()) {
                    return false;
                }
                String before = instance.timeline().currentId();
                instance.timeline().jumpTo("linked");
                if (!before.equals("linked")) {
                    director.reportStepChange(instance, before, "linked");
                }
                director.reportProgress(instance, true);
                return true;
            }
            case ABORT -> {
                boolean closed = sessions.close(playerId);
                if (closed) {
                    alignment.clearHold();
                    director.reportProgress(instance, true);
                }
                return closed;
            }
            default -> {
                return false;
            }
        }
    }

    @Override
    public void onPlayerGone(ObjectiveInstance instance, MissionObjectiveDirector director,
                             UUID playerId) {
        // Section 26/43: the operator lock is released, the objective is not cancelled, and the
        // hold is cleared - a lock that survived a logout would freeze the dish for everybody else.
        boolean was = sessions.has(playerId, instance.instanceId());
        sessions.close(playerId);
        if (was) {
            alignment.clearHold();
            director.reportProgress(instance, true);
        }
    }

    @Override
    public void onRelease(ObjectiveInstance instance, MissionObjectiveDirector director) {
        // "Hands off the wheel", and the clients are told now rather than at the next change.
        //
        // The forced push is the one thing this release path needs from the framework, and it is not
        // an optimisation: the ordinary push is gated on a change detector, and inside `releaseAll`
        // this hook runs while the instance is still registered, so a player's proximity answer has
        // not moved and nothing would be sent. The operator's client would keep showing a dish that
        // no longer exists AND keep holding them still, with no way out - the exact leak the session
        // keying exists to prevent.
        boolean anyoneHeld = !sessions.isEmpty();
        sessions.clear();
        alignment.reset();
        adjustLimiter.reset();
        if (anyoneHeld) {
            director.pushTrackerNow();
        }
    }

    @Override
    public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance instance,
                                               MissionObjectiveDirector director, double[] viewer,
                                               boolean inRange, boolean canInteract) {
        // The viewer-less shape, for a log line or a command. Nobody is identified, so nobody can be
        // holding the wheel; the held state is only ever a statement about a person.
        return toUiEntry(instance, director, null, viewer, inRange, canInteract);
    }

    @Override
    public ObjectiveUiSnapshot.Entry toUiEntry(ObjectiveInstance instance,
                                               MissionObjectiveDirector director, UUID viewerId,
                                               double[] viewer, boolean inRange,
                                               boolean canInteract) {
        // The wheel is held exactly while the viewer's session holds the operator lock, and never
        // once the objective is over.
        //
        // The `finished` half is not decoration: a component stops ticking as soon as its objective
        // leaves the live set, so a session can outlive the completion it happened during, and a
        // hold reported for a finished objective would hold a player still at a dish that has already
        // linked. Qualified here, the wire fact is unconditionally trustworthy - "holding, therefore
        // this objective is still running and this player has both hands on the wheel".
        boolean holding = !ObjectiveComponent.finished(instance) && sessions.holdsControls(viewerId);
        return ObjectiveUiSupport.entry(instance, director, viewer, inRange, canInteract, holding,
                currentStepLabel(instance), alignment.holdRemaining(), false,
                instance.guardState().anyFired(), describeReadout());
    }

    /** The read-out the HUD shows an operator: bearing, error and hold. */
    private String describeReadout() {
        return String.format(java.util.Locale.ROOT, "az %.1f\u00B0 (%+.1f\u00B0) el %.1f\u00B0",
                alignment.azimuth(), AngleMath.shortestDelta(alignment.azimuth(),
                        alignment.targetAzimuth()), alignment.elevation());
    }

    @Override
    public String currentStepLabel(ObjectiveInstance instance) {
        if (alignment.isLinkReady()) {
            return "Signal locked";
        }
        if (alignment.isAligned()) {
            return "Aligned - hold " + alignment.holdRemaining() + "t";
        }
        return "Adjusting";
    }

    @Override
    public String debugDescribe(ObjectiveInstance instance) {
        return "radar " + alignment.describe() + " | step=" + instance.timeline().describe()
                + " | " + sessions.describe() + " rejected=" + rejectedAdjusts
                + " rateLimited=" + rateLimitedAdjusts + " " + adjustLimiter.describe()
                + " | targetSource=" + instance.definition().radar().targetSource().name()
                + " identity=" + describeTargetIdentity(instance);
    }

    /**
     * True when the current target came from the seed provider rather than a fixed vector.
     *
     * <p>Printed by the debug command so a tester can tell "the dish is pointing somewhere random
     * because that is the mission" from "somebody left a debug vector in the definition".
     */
    public boolean isSeedDerivedTarget(ObjectiveInstance instance) {
        return instance.definition().radar().targetSource()
                == ObjectiveTypeConfig.RadarConfig.TargetSource.MISSION_SEED;
    }

    private String describeTargetIdentity(ObjectiveInstance instance) {
        return isSeedDerivedTarget(instance) ? "mission-seed" : "debug-vector";
    }

    /** Debug: pin the target (section 36). Server-side only, never reachable from a packet. */
    public void setTarget(ObjectiveInstance instance, double azimuth, double elevation) {
        alignment.setTarget(azimuth, elevation);
        instance.progress().set(Math.round(alignment.signalQuality() * 100.0));
    }

    /** Debug: put the dish at a known attitude (section 36). */
    public void setPosition(ObjectiveInstance instance, double azimuth, double elevation) {
        alignment.setPosition(azimuth, elevation);
        instance.progress().set(Math.round(alignment.signalQuality() * 100.0));
    }

    /** The seed-derived target for a fresh instance, for the debug command's read-out. */
    public static double[] deriveTargetFor(ObjectiveInstance instance) {
        ObjectiveTypeConfig.RadarConfig config = instance.definition().radar();
        return AngleMath.deriveDirection(instance.seed(), TARGET_SALT,
                config.minTargetElevation(), config.maxTargetElevation());
    }

    /** Deterministic salt used for the seed-derived bearing; named so the debug path matches. */
    public static final long TARGET_SALT = 0x5241444152L;
}
