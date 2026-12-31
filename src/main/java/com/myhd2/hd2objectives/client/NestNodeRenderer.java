package com.myhd2.hd2objectives.client;

import com.myhd2.hd2objectives.block.NestNodeBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.model.data.ModelData;

/** Renders the authored entrance with the node's synced damage tint. */
@OnlyIn(Dist.CLIENT)
public final class NestNodeRenderer implements BlockEntityRenderer<NestNodeBlockEntity> {
    private static final ResourceLocation RIM = ResourceLocation.fromNamespaceAndPath(
            "hd2objectives", "block/hive_rim_amber_v2");
    private final RandomSource random = RandomSource.create(0);

    public NestNodeRenderer(BlockEntityRendererProvider.Context context) {}

    @Override
    public void render(NestNodeBlockEntity entity, float partialTick, PoseStack pose,
                       MultiBufferSource buffers, int packedLight, int packedOverlay) {
        var state = entity.getBlockState();
        var model = Minecraft.getInstance().getBlockRenderer().getBlockModel(state);
        var buffer = buffers.getBuffer(Sheets.solidBlockSheet());
        float tint = (float) (0.42 + 0.58 * entity.healthRatio());
        random.setSeed(0);
        for (var quad : model.getQuads(state, null, random, ModelData.EMPTY, null)) {
            int light = RIM.equals(quad.getSprite().contents().name()) ? LightTexture.FULL_BRIGHT : packedLight;
            buffer.putBulkData(pose.last(), quad, tint, tint, tint, 1, light, packedOverlay);
        }
    }

    @Override
    public AABB getRenderBoundingBox(NestNodeBlockEntity entity) {
        return new AABB(entity.getBlockPos()).inflate(0.7, 1.1, 0.7);
    }

    @Override
    public int getViewDistance() {
        return 80;
    }
}
