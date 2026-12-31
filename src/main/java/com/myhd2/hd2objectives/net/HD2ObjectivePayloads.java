package com.myhd2.hd2objectives.net;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.server.ObjectiveActionHandler;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * The objective network channel.
 *
 * <p>Two payloads, one in each direction, on one channel version:
 * <ul>
 *   <li>{@code objective_action} — client to server, action intents only;</li>
 *   <li>{@code objective_state} — server to client, the tracker.</li>
 * </ul>
 *
 * <p><b>Why {@code optional()} rather than {@code required}.</b> A vanilla client, a proxy probe or
 * a client running the mod without HD2Enemies must still be able to join. Marking the channel
 * required would turn "this player cannot see the objective HUD" into "this player cannot connect",
 * which is a worse failure for a PvE server and is exactly the reasoning HD2Core already uses for
 * its handshake channel.
 *
 * <p><b>Threading.</b> NeoForge's payload handlers run on the main thread for play-phase packets,
 * but the handler is written through {@code enqueueWork} anyway. That keeps it correct if a future
 * payload is registered as {@code playToServer} with an explicit executor, and it makes the rule
 * visible: nothing on this channel touches server state off the main thread (section 3.4 of the
 * project rules).
 *
 * <p>Both directions are registered on both sides so the codecs are known everywhere; only the
 * receiving side ever runs a handler.
 */
@EventBusSubscriber(modid = HD2Objectives.MOD_ID)
public final class HD2ObjectivePayloads {

    /**
     * Channel version.
     *
     * <p>Independent of the mod version, exactly as HD2Core's protocol version is: a payload
     * change bumps this, and a build that forgot to bump it is a bug this constant makes
     * reviewable rather than invisible.
     */
    public static final String CHANNEL_VERSION = "1";

    private HD2ObjectivePayloads() {
    }

    @SubscribeEvent
    static void onRegisterPayloadHandlers(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(CHANNEL_VERSION).optional();
        registrar.playToServer(ObjectiveActionPayload.TYPE, ObjectiveActionPayload.STREAM_CODEC,
                HD2ObjectivePayloads::handleAction);
        registrar.playToServer(RadarPanelInput.TYPE, RadarPanelInput.CODEC, (input, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player)
                        com.myhd2.hd2objectives.server.MissionRadar.input(player, input);
                }));
        // v2 adds the fully raised dish position for valve operators.
        event.registrar("2").optional().playToClient(RadarPanelState.TYPE, RadarPanelState.CODEC, (packet, context) ->
                context.enqueueWork(() -> HD2ObjectiveBridges.client().onRadar(packet)));
        registrar.playToClient(ObjectiveStatePayload.TYPE, ObjectiveStatePayload.STREAM_CODEC,
                HD2ObjectivePayloads::handleState);
    }

    /** Server side: a player's intent. Validated in full before anything is touched. */
    private static void handleAction(ObjectiveActionPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ObjectiveActionHandler.onAction(payload, context));
    }

    /**
     * Client side: a tracker update.
     *
     * <p>Routed through a bridge rather than calling a client class directly, so a dedicated
     * server can register this channel safely — the same pattern HD2Core uses for its welcome
     * payload.
     */
    private static void handleState(ObjectiveStatePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> HD2ObjectiveBridges.client().onState(payload));
    }
}
