package com.myhd2.hd2objectives.server;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * Server-thread helpers that must never be reachable from the pure-JDK layer
 *.
 *
 * <p>Everything here reads live server state and is therefore called from events or from the
 * command path — never from a tick loop and never from a test. The class exists so that "which
 * thread may read what" is a single reviewable file rather than a rule spread across ten call
 * sites.
 */
public final class ServerObjectiveHooks {

    private ServerObjectiveHooks() {
    }

    /** The running server, or null before startup and after shutdown. */
    public static MinecraftServer server() {
        return ServerLifecycleHooks.getCurrentServer();
    }

    /**
     * The mission tick for a level.
     *
     * <p>Uses the level's own game time rather than a wall clock: it is monotonic within a world,
     * it survives a pause, and it is the same number the rest of the game reasons about. A mission
     * world is created fresh, so its game time starts near zero — which is what makes a
     * {@code createdTick} in a log line meaningful.
     */
    public static int tickOf(ServerLevel level) {
        return level == null ? 0 : (int) (level.getGameTime() & 0x7FFFFFFFL);
    }

    /** The world key the objective runtime uses: the dimension's resource location, as text. */
    public static String worldKeyOf(ServerLevel level) {
        return level == null ? "" : level.dimension().location().toString();
    }
}
