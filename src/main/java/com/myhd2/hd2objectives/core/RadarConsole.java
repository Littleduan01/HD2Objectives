package com.myhd2.hd2objectives.core;

import java.util.ArrayList;
import java.util.UUID;

/** Server clock and input rules for a generated radar site. No world or player references. */
public final class RadarConsole {
    public static final int CODE_LENGTH = 5;
    public static final int CODE_COUNT = 1 << (2 * CODE_LENGTH);
    public static final int LOAD_TICKS = 60, LIFT_TICKS = 600, GESTURE_TICKS = 8;
    public static final int UP = 0, LEFT = 1, DOWN = 2, RIGHT = 3, OPEN = 4, CLOSE = 5;

    public enum Stage {
        OFF("radar_off"), CODE("radar_code"), LOADING("radar_loading"), SWITCH("radar_switch"),
        LIFTING("radar_lifting"), ALIGN("radar_aim"), READY("radar_ready"),
        UPLOADING("uploading"), DONE("linked");

        public final String step;
        Stage(String step) { this.step = step; }
        public boolean keyboard() { return this == OFF || this == CODE || this == SWITCH; }
    }

    public static StepTimeline timeline() {
        var steps = new ArrayList<ObjectiveStep>();
        Stage[] stages = Stage.values();
        for (Stage stage : stages) {
            String next = stage == Stage.DONE ? null : stages[stage.ordinal() + 1].step;
            steps.add(new ObjectiveStep(stage.step, stage.name(), 0, next == null
                    ? ObjectiveStep.ProgressKind.FULL : ObjectiveStep.ProgressKind.DERIVED, next));
        }
        return StepTimeline.of(steps);
    }

    private final RadarAlignment dish;
    private final int timeout;
    private final int uploadTicks;
    private Stage stage = Stage.OFF;
    private int elapsed, sequence, progress, session, lastTurn, lastInput, lastOpen;
    private int failureUntil, gestureUntil, gesture = -1, keyTick, keyCount;
    private UUID operator, actor;
    private boolean turned;

    public RadarConsole(ObjectiveTypeConfig.RadarConfig config, int uploadTicks) {
        dish = RadarAlignment.forConfig(config);
        timeout = config.operatorTimeoutTicks();
        this.uploadTicks = Math.max(1, uploadTicks);
    }

    public RadarAlignment dish() { return dish; }
    public Stage stage() { return stage; }
    public int elapsed() { return elapsed; }
    public int duration() {
        return switch (stage) {
            case LOADING -> LOAD_TICKS;
            case LIFTING -> LIFT_TICKS;
            case UPLOADING -> uploadTicks;
            default -> 0;
        };
    }
    public int percent() {
        return switch (stage) {
            case OFF -> 0;
            case CODE -> progress * 2;
            case LOADING -> 10 + 5 * elapsed / LOAD_TICKS;
            case SWITCH -> 15;
            case LIFTING -> 15 + 35 * elapsed / LIFT_TICKS;
            case ALIGN -> 50;
            case READY -> 60;
            case UPLOADING -> 60 + 40 * elapsed / uploadTicks;
            case DONE -> 100;
        };
    }

    public UUID operator() { return operator; }
    public UUID actor(int now) { return gestureUntil > now ? actor : operator; }
    public int session() { return session; }
    public int sequence() { return sequence; }
    public int progress() { return progress; }
    public int failureTicks(int now) { return Math.max(0, failureUntil - now); }
    public int gesture() { return gesture; }
    public int gestureTicks(int now) { return Math.max(0, gestureUntil - now); }
    public boolean owns(UUID id) { return id != null && id.equals(operator); }

    /** Lock the first operator's actual ship once. Reopening or changing operators cannot reroll. */
    public boolean open(UUID id, int now, int code, double dx, double dy, double dz) {
        if (id == null || operator != null || (stage == Stage.ALIGN && turned && dish.isAligned())
                || (!stage.keyboard() && stage != Stage.ALIGN)
                || (session != 0 && now - lastOpen < 5)) return false;
        if (stage == Stage.OFF) {
            if (code < 0 || code >= CODE_COUNT || !Double.isFinite(dx + dy + dz)) return false;
            double yaw = AngleMath.wrapAzimuth(Math.toDegrees(Math.atan2(-dx, dz)));
            double pitch = Math.clamp(Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))),
                    dish.minElevation(), dish.maxElevation());
            dish.setTarget(yaw, pitch);
            // Always require a deliberate valve adjustment, even for a ship at true south.
            dish.setPosition(AngleMath.absoluteDelta(yaw, 0) < 30 ? 90 : 0, 0);
            sequence = code;
            stage = Stage.CODE;
        }
        if (++session == 0) session++;
        operator = actor = id;
        lastOpen = lastInput = now;
        gesture = -1;
        gestureUntil = now;
        return true;
    }

    public boolean close(UUID id) {
        if (!owns(id)) return false;
        operator = actor = null;
        gestureUntil = 0;
        return true;
    }

    /** No client-supplied angles, timer values, phase transitions or completion flags. */
    public boolean input(UUID id, int token, int key, int now) {
        if (!owns(id) || token != session) return false;
        if (key == CLOSE) return close(id);
        if (key < UP || key > RIGHT) return false;
        if (keyTick != now) { keyTick = now; keyCount = 0; }
        if (keyCount >= 4) return false;
        keyCount++;
        switch (stage) {
            case CODE -> {
                if (key == ((sequence >>> (2 * progress)) & 3)) {
                    failureUntil = 0;
                    if (++progress == CODE_LENGTH) stage = Stage.LOADING;
                } else {
                    progress = 0;
                    failureUntil = now + 12;
                }
            }
            case SWITCH -> {
                if (key != UP) return false;
                stage = Stage.LIFTING;
                operator = null; // release movement, retain the upward stroke for observers
            }
            case ALIGN -> {
                if ((key != LEFT && key != RIGHT) || (turned && lastTurn == now)) return false;
                lastTurn = now;
                turned = true;
                dish.adjust(key == LEFT ? -dish.stepDegrees() : dish.stepDegrees(), true);
                if (dish.isAligned()) {
                    // Mechanical detent: releasing a held key over a network cannot overshoot.
                    dish.setPosition(dish.targetAzimuth(), dish.targetElevation());
                    operator = null;
                }
            }
            default -> { return false; }
        }
        lastInput = now;
        actor = id;
        gesture = key;
        gestureUntil = now + GESTURE_TICKS;
        return true;
    }

    /** Only the server's data_upload self-call listener may cross this boundary. */
    public boolean startUpload() {
        if (stage != Stage.READY) return false;
        stage = Stage.UPLOADING;
        return true;
    }

    public void tick(int now, boolean attended) {
        if (operator != null && timeout > 0 && now - lastInput >= timeout) close(operator);
        switch (stage) {
            case LOADING -> {
                if (++elapsed >= LOAD_TICKS) { elapsed = 0; stage = Stage.SWITCH; }
            }
            case LIFTING -> {
                if (++elapsed >= LIFT_TICKS) {
                    elapsed = 0;
                    dish.setPosition(dish.azimuth(), dish.targetElevation());
                    stage = Stage.ALIGN;
                }
            }
            case ALIGN -> {
                if (turned && dish.isAligned()) {
                    dish.tick(1);
                    if (dish.isLinkReady()) stage = Stage.READY;
                }
            }
            case UPLOADING -> {
                if (attended && ++elapsed >= uploadTicks) stage = Stage.DONE;
            }
            default -> { }
        }
    }

    /** Reuse the 192-model-unit travel of the authored 4 s clip on the 30 s server clock. */
    public static float liftOffset(float ticks) {
        float u = Math.clamp(ticks / LIFT_TICKS, 0F, 1F);
        return 192F * u * u * (3F - 2F * u);
    }
}
