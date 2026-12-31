package com.myhd2.hd2objectives.server;

import java.util.List;
import java.util.UUID;

/**
 * How the objective layer tells the stratagem layer that a mission stratagem's effect is running.
 *
 * <p><b>Why this indirection exists.</b> {@code TerminalComponent} and the rest of the decision layer
 * are covered by tests that run on a <b>pure JDK classpath</b> — {@code build.gradle} gives the test
 * source set JUnit and nothing else, deliberately, so the rules can be checked without booting a game.
 * That means those classes must not reference NeoForge at all: the JVM resolves a method's types when
 * it first runs it, so a single {@code NeoForge.EVENT_BUS.post(...)} inside {@code TerminalComponent}
 * makes every test that touches an upload die with
 * {@code NoClassDefFoundError: net/neoforged/bus/api/Event}.
 *
 * <p>That is exactly what happened when the progress bar was first wired: 38 tests failed, none of
 * them for a logic reason. The fix is not to weaken the tests, it is to keep the NeoForge reference
 * where NeoForge already lives — {@link ObjectiveEvents}, which is a {@code @EventBusSubscriber} and
 * therefore already unloadable in a pure-JDK test.
 *
 * <p><b>What crosses the boundary.</b> Primitive-ish facts only: an id, a boolean, a fraction, and a
 * list of player UUIDs. No event object, no level, no entity — so this interface can be implemented,
 * stubbed or left unset without any of that machinery. It is unset by default, which is what a unit
 * test gets and also what a server that never registers it degrades to: the bar simply never appears.
 */
public interface StratagemProgressSink {

    /**
     * Reports a throttled progress sample, or that the effect stopped.
     *
     * @param instanceId  which objective instance, for the caller's own bookkeeping
     * @param stratagemId the stratagem that operates it, as a namespaced id string
     * @param players     the players to tell — the same in-range list the upload rate uses
     * @param progress    0..1
     * @param active      false means "clear the bar"
     */
    void publish(UUID instanceId, String stratagemId, List<UUID> players, float progress,
                 boolean active);

    /** The current sink, or a no-op when nothing has registered one. */
    static StratagemProgressSink current() {
        return Holder.SINK;
    }

    /**
     * Installs the real sink. Called once from the mod's event subscriber on the game bus.
     *
     * <p>Not synchronized: it is written once during mod construction and read from the server thread,
     * and a torn read is impossible for a reference. The {@code volatile} is for visibility only.
     */
    static void install(StratagemProgressSink sink) {
        Holder.SINK = sink == null ? (a, b, c, d, e) -> { } : sink;
    }

    /** Test hook: drops back to the no-op. */
    static void reset() {
        Holder.SINK = (a, b, c, d, e) -> { };
    }

    /** Holder so the no-op is created once, not per call. */
    final class Holder {
        private Holder() {
        }

        static volatile StratagemProgressSink SINK = (a, b, c, d, e) -> { };
    }
}
