package com.myhd2.hd2objectives.client;

import com.myhd2.hd2objectives.HD2ObjectiveBlockEntities;
import com.myhd2.hd2objectives.HD2Objectives;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * The three structure renderers' registration.
 *
 * <p><b>Why this is not a second {@code @Mod} class.</b> It was, and it crashed the mod on
 * <i>both</i> sides at load time:
 *
 * <pre>
 * Mod loading issue for: hd2objectives
 *   java.lang.NullPointerException: Cannot invoke "java.lang.Class.getName()" because "cls" is null
 *     at FMLModContainer.&lt;init&gt;(FMLModContainer.java:70)
 * </pre>
 *
 * <p>{@code FMLModContainer} resolves each mod class through {@code Class.forName(module, name)} and
 * hands a failure to its exception handler, which leaves a null in the list it then calls
 * {@code getName()} on. With two {@code @Mod} entries for one mod id — the common class and a
 * {@code @Mod(dist = Dist.CLIENT)} one — the dist filter did not keep them apart, so the dedicated
 * server tried to resolve a class the runtime-dist-cleaner had already stripped, and nothing loaded.
 *
 * <p>The lesson is narrow and worth keeping: <b>one mod id, one {@code @Mod} class.</b> Dist
 * separation here is done with {@code @EventBusSubscriber(value = Dist.CLIENT)} instead, which this
 * class uses — the automatic subscriber only reflects over a class whose declared side includes the
 * running side, so a dedicated server never touches this class at all.
 *
 * <p>Block entity renderers draw the terminal screen, the moving radar, and nest damage.
 */
@EventBusSubscriber(modid = HD2Objectives.MOD_ID, value = Dist.CLIENT)
public final class HD2ObjectiveClient {

    private HD2ObjectiveClient() {
    }

    @SubscribeEvent
    public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(HD2ObjectiveBlockEntities.TERMINAL.get(),
                TerminalRenderer::new);
        event.registerBlockEntityRenderer(HD2ObjectiveBlockEntities.RADAR.get(),
                RadarRenderer::new);
        event.registerBlockEntityRenderer(HD2ObjectiveBlockEntities.NEST_NODE.get(),
                NestNodeRenderer::new);
        HD2Objectives.logger().info("[HD2Objectives] client renderers registered ({})",
                HD2Objectives.version());
    }
}
