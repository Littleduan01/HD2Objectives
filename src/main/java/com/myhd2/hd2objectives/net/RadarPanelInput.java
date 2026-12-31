package com.myhd2.hd2objectives.net;

import com.myhd2.hd2objectives.HD2Objectives;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** One physical key. The server resolves both devices, bearing, timers and mission ownership. */
public record RadarPanelInput(UUID site, int session, int key) implements CustomPacketPayload {
    public static final Type<RadarPanelInput> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(HD2Objectives.MOD_ID, "radar_key"));
    public static final StreamCodec<FriendlyByteBuf, RadarPanelInput> CODEC = StreamCodec.of(
            (b, p) -> { b.writeUUID(p.site); b.writeInt(p.session); b.writeByte(p.key); },
            b -> new RadarPanelInput(b.readUUID(), b.readInt(), b.readUnsignedByte()));
    @Override public Type<RadarPanelInput> type() { return TYPE; }
}
