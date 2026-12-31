package com.myhd2.hd2objectives.client;

import com.myhd2.hd2objectives.block.TerminalBlockEntity;
import com.myhd2.hd2objectives.net.RadarPanelState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class TerminalRenderer implements BlockEntityRenderer<TerminalBlockEntity> {
    private final Font font;

    public TerminalRenderer(BlockEntityRendererProvider.Context context) {
        font = context.getFont();
    }

    @Override
    public void render(TerminalBlockEntity entity, float partialTick, PoseStack pose,
                       MultiBufferSource buffers, int packedLight, int packedOverlay) {
        if (entity.radarConsole()) {
            renderConsole(entity, pose, buffers);
            return;
        }
        if (!entity.isPowered() && !entity.isFailed()) {
            return;
        }
        int colour = entity.isFinished() ? ObjectiveBoxes.HD2_GREEN
                : entity.isFailed() ? ObjectiveBoxes.HD2_RED : ObjectiveBoxes.HD2_YELLOW;
        VertexConsumer buffer = buffers.getBuffer(ObjectiveBoxes.renderType());
        pose.pushPose();
        // Match the rotation origin and slant of the exported screen glass.
        pose.rotateAround(Axis.XP.rotationDegrees(22.5F), 8 / 16F, 12 / 16F, 5.65F / 16F);
        float z = 5.37F / 16F;
        ObjectiveBoxes.line(pose, buffer, new float[]{-2 / 16F, 14 / 16F, z},
                new float[]{18 / 16F, 14 / 16F, z}, colour);
        float endpoint = (-2 + entity.progress() / 5F) / 16F;
        ObjectiveBoxes.line(pose, buffer, new float[]{-2 / 16F, 15 / 16F, z},
                new float[]{endpoint, 15 / 16F, z}, colour);
        pose.popPose();
    }

    private void renderConsole(TerminalBlockEntity entity, PoseStack pose, MultiBufferSource buffers) {
        // industrial_floor_console.json has a recessed north face from (-3.51,12.98) to
        // (19.51,21.93) at z=5.398. Seen from the north, screen right is world -X.
        pose.pushPose();
        pose.rotateAround(Axis.XP.rotationDegrees(22.5F), 8 / 16F, 12 / 16F, 5.65F / 16F);
        pose.translate(19.52F / 16F, 21.94F / 16F, 5.35F / 16F);
        pose.scale(-23.04F / (16 * RadarDisplay.WIDTH), -8.97F / (16 * RadarDisplay.HEIGHT), -1F / 175);
        Glass pen = new Glass(pose, buffers, font);
        RadarPanelState state = RadarPanelClient.screen(entity);
        if (state == null || entity.isFinished() || entity.isFailed()) {
            RadarDisplay.standby(pen, entity.isFinished(), entity.isFailed());
        } else {
            RadarDisplay.draw(pen, state.stage(), state.sequence(), state.progress(), state.failureTicks(),
                    state.elapsed(), state.duration(), state.azimuth(), state.target(), state.tolerance(),
                    state.occupied(), state.aligned(), state.running());
        }
        pose.popPose();
    }

    private record Glass(PoseStack pose, MultiBufferSource buffers, Font font) implements RadarDisplay.Pen {
        @Override
        public void quad(int layer, int color, float x0, float y0, float x1, float y1,
                         float x2, float y2, float x3, float y3) {
            VertexConsumer vertices = buffers.getBuffer(RenderType.debugQuads());
            var matrix = pose.last().pose();
            float z = layer * 0.18F;
            vertices.addVertex(matrix, x0, y0, z).setColor(color);
            vertices.addVertex(matrix, x1, y1, z).setColor(color);
            vertices.addVertex(matrix, x2, y2, z).setColor(color);
            vertices.addVertex(matrix, x3, y3, z).setColor(color);
        }

        @Override
        public void text(String value, float cx, float cy, float height, float maxWidth, int color) {
            int width = font.width(value);
            float scale = Math.min(height / font.lineHeight, maxWidth / Math.max(1, width));
            pose.pushPose();
            pose.translate(cx, cy, 1.1F);
            pose.scale(scale, scale, 1);
            font.drawInBatch(value, -width * .5F, -font.lineHeight * .5F, color, false,
                    pose.last().pose(), buffers, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
            pose.popPose();
        }
    }

    @Override
    public AABB getRenderBoundingBox(TerminalBlockEntity entity) {
        return new AABB(entity.getBlockPos()).inflate(0.5, 0, 0).expandTowards(0, 0.5, 0);
    }

    @Override
    public int getViewDistance() {
        return 64;
    }
}
