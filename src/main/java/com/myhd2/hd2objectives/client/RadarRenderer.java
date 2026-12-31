package com.myhd2.hd2objectives.client;

import com.myhd2.hd2objectives.HD2Objectives;
import com.myhd2.hd2objectives.block.RadarStationBlock;
import com.myhd2.hd2objectives.block.RadarStationBlockEntity;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoBlockRenderer;

@OnlyIn(Dist.CLIENT)
public final class RadarRenderer extends GeoBlockRenderer<RadarStationBlockEntity> {
    public RadarRenderer(BlockEntityRendererProvider.Context context) {
        super(new RadarModel());
    }

    @Override
    public AABB getRenderBoundingBox(RadarStationBlockEntity entity) {
        return new AABB(entity.getBlockPos()).inflate(3, 0, 3).expandTowards(0, 15, 0);
    }

    @Override
    public int getViewDistance() {
        return 96;
    }

    @SuppressWarnings("deprecation") // GeckoLib 4.9 requires the legacy abstract resource getters.
    private static final class RadarModel extends GeoModel<RadarStationBlockEntity> {
        private static final ResourceLocation GEOMETRY = asset("geo/block/retro_lidar_station.geo.json");
        private static final ResourceLocation TEXTURE = asset("textures/block/retro_lidar_station.png");
        private static final ResourceLocation LINKED = asset("textures/block/retro_lidar_station_linked.png");
        private static final ResourceLocation ANIMATION = asset("animations/block/retro_lidar_station.animation.json");

        @Override
        public ResourceLocation getModelResource(RadarStationBlockEntity entity) {
            return GEOMETRY;
        }

        @Override
        public ResourceLocation getTextureResource(RadarStationBlockEntity entity) {
            return entity.isLinked() ? LINKED : TEXTURE;
        }

        @Override
        public ResourceLocation getAnimationResource(RadarStationBlockEntity entity) {
            return ANIMATION;
        }

        @Override
        public void setCustomAnimations(RadarStationBlockEntity entity, long instanceId,
                                        AnimationState<RadarStationBlockEntity> state) {
            // The idle dish follows its mount. A bound radar receives a world-space bearing.
            if (entity.missionDish()) {
                float lift = com.myhd2.hd2objectives.core.RadarConsole.liftOffset(
                        entity.liftTicks(state.getPartialTick()));
                getBone("carriage").ifPresent(bone -> bone.setPosY(lift));
            }
            float mountYaw = entity.getBlockState().getValue(RadarStationBlock.FACING).toYRot();
            float localYaw = entity.isBound() ? entity.dishYaw() - mountYaw : entity.dishYaw();
            getBone("yaw").ifPresent(bone -> bone.setRotY((float) Math.toRadians(-localYaw)));
            // The aperture faces local -Z. Positive rotation around X tips it toward the sky.
            float pitch = entity.missionDish() ? entity.dishPitch() : -entity.dishPitch();
            getBone("pitch").ifPresent(bone -> bone.setRotX((float) Math.toRadians(pitch)));
        }

        private static ResourceLocation asset(String path) {
            return ResourceLocation.fromNamespaceAndPath(HD2Objectives.MOD_ID, path);
        }
    }
}
