package com.myhd2.hd2objectives;

import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.slf4j.Logger;

/**
 * HD2Objectives — the MyHD2 mission objective framework.
 *
 * <p><b>Owns:</b> data-driven objective definitions, the mission-scoped objective runtime, the
 * explicit objective state machine, server-authoritative interaction, the objective guard request
 * path into , the tracker HUD payload, the three vertical slices (terminal upload,
 * radar station, Terminid nest) and the mission-local result snapshot.
 *
 * <p><b>Does not own:</b> enemies, spawning, encounters, difficulty, composition, breach or
 * patrol. Every one of those stays in HD2Enemies and is reached through a single call
 * ({@code spawnEncounter}). Section 9 of the work order is explicit that this module must not
 * become a second director, and section 57 lists "rewrite the  director" and "build a second
 * enemy spawn system" as immediate STOP conditions.
 *
 * <p>Also does not own: rewards, the wallet, the database, mission routing or mission lifecycle
 * (HD2Game / HD2Proxy), and mission placement generation (deferred to ). The module talks to
 * none of them — section 3 requires that it depend on neither HD2Game nor HD2Proxy and never touch
 * MySQL.
 *
 * <p><b>Dedicated-server safe.</b> Every renderer, screen and key handler lives in
 * {@code com.myhd2.hd2objectives.client} and is reached only through client-only events. A class
 * annotated {@code @OnlyIn(Dist.CLIENT)} is never referenced from a common class, so a dedicated
 * server can load this mod without linking against a client-only type.
 */
@Mod(HD2Objectives.MOD_ID)
public final class HD2Objectives {

    public static final String MOD_ID = "hd2objectives";

    /**
     * Fallback used only when the mod container cannot be queried.
     *
     * <p> spent a live-test round chasing a banner that printed a hardcoded version
     * after the jar had moved on. The lesson is structural, not a patch: the version is read from
     * the container every time, and this constant exists only so a failure to resolve cannot be
     * the reason a server refuses to start.
     */
    public static final String FALLBACK_VERSION = "0.1.0";

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The live mod version, read from the mod container. Never a constant. */
    public static String version() {
        try {
            return net.neoforged.fml.ModList.get().getModContainerById(MOD_ID)
                    .map(container -> String.valueOf(container.getModInfo().getVersion()))
                    .orElse(FALLBACK_VERSION);
        } catch (Throwable ignored) {
            return FALLBACK_VERSION;
        }
    }

    public HD2Objectives(IEventBus modBus) {
        HD2ObjectiveBlocks.register(modBus);
        HD2ObjectiveBlockEntities.register(modBus);

        // Objective definitions are data-driven (data/hd2objectives/objectives/*.json).
        // Without this listener the registry stays empty and /hd2objective create knows no types.
        // The loader discovers every JSON in the directory, so adding an objective is adding a
        // file - section 63's success criterion - and never an edit to a loader.
        NeoForge.EVENT_BUS.addListener(
                com.myhd2.hd2objectives.data.ObjectiveDefinitionLoader::onAddReloadListener);

        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                com.myhd2.hd2objectives.command.HD2ObjectiveCommand.register(event.getDispatcher()));

        // The data-upload stratagem. HD2Weapons cannot call into this module (that would be a
        // dependency cycle - HD2Objectives already compiles against HD2Weapons), so it publishes a
        // public event and this module subscribes. See UploadRequestListener for why the event is a
        // request that authorises nothing.
        //
        // Installed explicitly inside a try/catch rather than with @EventBusSubscriber: the
        // listener's own signature names a HD2Weapons type, so on a server without HD2Weapons an
        // annotation scan would fail while loading THIS mod. The fallback is correct and small -
        // the terminal's interact key, which never depended on HD2Weapons - and the only thing lost
        // is the "enter the code at the console" path.
        try {
            com.myhd2.hd2objectives.server.UploadRequestListener.install();
        } catch (Throwable t) {
            LOGGER.warn("[HD2Objectives] the data-upload stratagem path is unavailable "
                    + "(HD2Weapons missing, or older than the event it publishes): {}", t.toString());
        }

        LOGGER.info("[HD2Objectives] {} initialised - objective framework ready (definitions "
                + "load on datapack reload)", version());
    }

    public static Logger logger() {
        return LOGGER;
    }
}
