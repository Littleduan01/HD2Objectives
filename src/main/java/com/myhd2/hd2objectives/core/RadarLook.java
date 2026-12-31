package com.myhd2.hd2objectives.core;

/** First-person yaw/pitch for the raised dish. Uses the shortest turn across north. */
public final class RadarLook {
    public static final int LIFT_MS = 380;
    public record Angles(float yaw, float pitch) {}

    private RadarLook() {}

    public static Angles aim(float fromYaw, float fromPitch, double dx, double dy, double dz, long elapsedMs) {
        double flat = Math.hypot(dx, dz);
        double yaw = flat < 1e-6 ? fromYaw : Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = -Math.toDegrees(Math.atan2(dy, flat));
        double t = Math.clamp((double) elapsedMs / LIFT_MS, 0, 1);
        double eased = t * t * (3 - 2 * t);
        return new Angles((float)(fromYaw + AngleMath.shortestDelta(fromYaw, yaw) * eased),
                (float)(fromPitch + (pitch - fromPitch) * eased));
    }
}
