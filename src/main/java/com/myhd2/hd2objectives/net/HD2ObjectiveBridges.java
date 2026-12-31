package com.myhd2.hd2objectives.net;

/**
 * The alias the network layer calls.
 *
 * <p>Exists so the payload handler and the client bootstrap can each name something short and
 * stable. Both reach the same holder in {@link HD2ObjectiveClientBridge}; there is no second
 * implementation and no second static.
 */
public final class HD2ObjectiveBridges {

    private HD2ObjectiveBridges() {
    }

    /** The installed bridge: the client HUD, or a no-op on a dedicated server. */
    public static HD2ObjectiveClientBridge client() {
        return HD2ObjectiveClientBridge.client();
    }

    /** Called by the client bootstrap. Never reachable from common code. */
    public static void install(HD2ObjectiveClientBridge bridge) {
        HD2ObjectiveClientBridge.install(bridge);
    }
}
