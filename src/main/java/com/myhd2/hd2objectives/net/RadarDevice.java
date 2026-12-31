package com.myhd2.hd2objectives.net;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Device geometry shared by server validation, prompt placement and the reaching hand. */
public final class RadarDevice {
    private RadarDevice() {}
    private static final double ANGLE = Math.toRadians(22.5);
    public static final Vec3 UP = new Vec3(0, Math.cos(ANGLE), Math.sin(ANGLE));
    private static final Vec3 NORMAL = new Vec3(0, Math.sin(ANGLE), -Math.cos(ANGLE));
    private static final double REACH = 2.5;

    public static Vec3 center(BlockPos pos, boolean wheel) {
        if (wheel) return Vec3.atCenterOf(pos);
        return Vec3.atLowerCornerOf(pos).add(.5, .75, 5.65 / 16)
                .add(UP.scale(5.455 / 16)).add(NORMAL.scale(.252 / 16));
    }

    public static boolean matches(Player player, BlockPos pos, boolean wheel, boolean aim) {
        Vec3 eye = player.getEyePosition();
        Vec3 point = center(pos, wheel);
        Vec3 offset = eye.subtract(point);
        if (offset.lengthSqr() > REACH * REACH || (!wheel && offset.dot(NORMAL) <= 0)) return false;
        if (aim) {
            Vec3 look = player.getLookAngle();
            if (wheel) {
                var hit = new AABB(pos).inflate(.06).clip(eye, eye.add(look.scale(REACH)));
                if (hit.isEmpty()) return false;
                point = hit.get();
            } else {
                double approach = -look.dot(NORMAL);
                if (approach < .05) return false;
                double distance = offset.dot(NORMAL) / approach;
                if (distance > REACH) return false;
                Vec3 hit = eye.add(look.scale(distance));
                Vec3 delta = hit.subtract(point);
                if (Math.abs(delta.x) > .74 || Math.abs(delta.dot(UP)) > .30) return false;
                point = hit;
            }
        }
        var hit = player.level().clip(new ClipContext(eye, point, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, player));
        return hit.getType() != HitResult.Type.BLOCK || hit.getBlockPos().equals(pos);
    }
}
