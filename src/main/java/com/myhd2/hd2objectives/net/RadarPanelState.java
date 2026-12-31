package com.myhd2.hd2objectives.net;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.core.RadarConsole.Stage;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/** Small, nearby-only display snapshot. Operator and gesture actor differ just after release. */
public record RadarPanelState(ResourceLocation world, UUID site, BlockPos terminal, BlockPos valve,
        Vec3 dishPivot, Stage stage, int elapsed, int duration, boolean running, int sequence, int progress,
        int failureTicks, float azimuth, float target, float tolerance, boolean aligned,
        UUID actor, int session, int gesture, int gestureTicks) implements CustomPacketPayload {
    public static final UUID NOBODY = new UUID(0, 0);
    public static final Type<RadarPanelState> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(HD2Objectives.MOD_ID, "radar_display"));
    public static final StreamCodec<FriendlyByteBuf, RadarPanelState> CODEC = StreamCodec.of(
            (b, p) -> {
                b.writeResourceLocation(p.world);
                b.writeUUID(p.site);
                b.writeBlockPos(p.terminal);
                b.writeBlockPos(p.valve);
                b.writeVec3(p.dishPivot);
                b.writeByte(p.stage.ordinal());
                b.writeInt(p.elapsed);
                b.writeInt(p.duration);
                b.writeBoolean(p.running);
                b.writeShort(p.sequence);
                b.writeByte(p.progress);
                b.writeByte(p.failureTicks);
                b.writeFloat(p.azimuth);
                b.writeFloat(p.target);
                b.writeFloat(p.tolerance);
                b.writeBoolean(p.aligned);
                b.writeUUID(p.actor);
                b.writeInt(p.session);
                b.writeByte(p.gesture);
                b.writeByte(p.gestureTicks);
            }, b -> new RadarPanelState(b.readResourceLocation(), b.readUUID(), b.readBlockPos(),
                    b.readBlockPos(), b.readVec3(), stageAt(b.readUnsignedByte()), b.readInt(), b.readInt(),
                    b.readBoolean(), b.readUnsignedShort(), b.readUnsignedByte(), b.readUnsignedByte(),
                    b.readFloat(), b.readFloat(), b.readFloat(), b.readBoolean(), b.readUUID(),
                    b.readInt(), b.readByte(), b.readUnsignedByte()));

    private static Stage stageAt(int index) {
        if (index >= Stage.values().length) throw new IllegalArgumentException("Invalid radar stage");
        return Stage.values()[index];
    }

    public boolean occupied() { return session != 0; }
    public boolean atValve() { return stage == Stage.ALIGN; }

    public RadarPanelState aged(int age) {
        if (age <= 0) return this;
        return new RadarPanelState(world, site, terminal, valve, dishPivot, stage,
                running ? Math.min(duration, elapsed + age) : elapsed, duration, running,
                sequence, progress, Math.max(0, failureTicks - age), azimuth, target, tolerance,
                aligned, actor, session, gesture, Math.max(0, gestureTicks - age));
    }

    @Override public Type<RadarPanelState> type() { return TYPE; }
}
