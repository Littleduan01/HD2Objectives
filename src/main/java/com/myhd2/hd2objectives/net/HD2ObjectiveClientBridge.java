package com.myhd2.hd2objectives.net;

/**
 * The server-safe seam in front of the client.
 *
 * <p>A dedicated server loads and registers the objective channel, so the channel's handler must
 * never name a client-only class. This interface is that boundary: the common code calls
 * {@link #client()}, and the implementation it finds is either the real client HUD or the no-op.
 *
 * <p>It is written by hand rather than with {@code DistExecutor} or a service loader because the
 * project already has this pattern in HD2Core ({@code HD2Bridges}) and because the failure mode
 * matters: if the client implementation is missing, the HUD silently does not draw — it must not
 * throw, and it must not be possible for the server to link it by accident.
 *
 * <p>The default is a no-op, so a classpath without a client still answers every call.
 */
public interface HD2ObjectiveClientBridge {

    /** A tracker update arrived from the server. */
    void onState(ObjectiveStatePayload payload);

    /** The connection went away; drop the tracked state. */
    default void onRadar(RadarPanelState packet) {}

    void onDisconnect();

    /**
     * The installed implementation.
     *
     * <p>Held in a static field that only the client bootstrap assigns. Volatile because the
     * client assigns it during mod construction while the network thread may already be running;
     * without it, a handler could read a stale no-op and swallow the first snapshot.
     */
    final class Holder {
        private static volatile HD2ObjectiveClientBridge instance = new Noop();

        private Holder() {
        }

        public static HD2ObjectiveClientBridge get() {
            return instance;
        }

        public static void set(HD2ObjectiveClientBridge bridge) {
            instance = bridge == null ? new Noop() : bridge;
        }
    }

    /** The bridge a server sees. */
    static HD2ObjectiveClientBridge client() {
        return Holder.get();
    }

    /** Installs the client implementation. Called from the client bootstrap only. */
    static void install(HD2ObjectiveClientBridge bridge) {
        Holder.set(bridge);
    }

    /** Does nothing, safely. */
    final class Noop implements HD2ObjectiveClientBridge {
        @Override
        public void onState(ObjectiveStatePayload payload) {
            // A server has no HUD. Reaching here is normal when a server sends a tracker update to
            // itself during a debug command, and it must stay silent.
        }

        @Override
        public void onDisconnect() {
        }
    }
}
