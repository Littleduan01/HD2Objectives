package com.myhd2.hd2objectives.block;

import com.myhd2.hd2objectives.HD2ObjectiveBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import software.bernie.geckolib.animatable.GeoBlockEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * The radar mount's block entity.
 *
 * <p>Carries the dish's azimuth and elevation so the client can rotate the model (section 48:
 * "mechanical rotation driven by azimuth/elevation"). Those two floats plus a linked flag are the
 * entire client-visible state of the mechanic — the alignment maths, the tolerance window, the hold
 * counter and the target all stay on the server (section 14).
 *
 * <p><b>What is deliberately absent.</b> No target azimuth, no tolerance, no hold counter. A client
 * that knew the target could compute the answer, and while that would not let it <i>complete</i> the
 * objective (there is no such verb on the wire), it would turn a two-player coordination mechanic
 * into a read-out. The operator gets the bearing error from the tracker payload, which the server
 * computes and is free to withhold.
 */
public class RadarStationBlockEntity extends ObjectiveBlockEntity implements GeoBlockEntity {
    private static final RawAnimation LIFT = RawAnimation.begin().thenPlayAndHold("animation.lidar.lift");
    private final AnimatableInstanceCache animationCache = GeckoLibUtil.createInstanceCache(this);

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        // Mission sites are sampled from server time (including after entering view mid-lift).
        controllers.add(new AnimationController<>(this, "lift", 0, state -> missionDish()
                ? PlayState.STOP : switch (objectiveState()) {
            case "ACTIVE", "COMPLETING", "COMPLETED" -> state.setAndContinue(LIFT);
            default -> PlayState.STOP;
        }));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return animationCache;
    }

    public RadarStationBlockEntity(BlockPos pos, BlockState state) {
        super(HD2ObjectiveBlockEntities.RADAR.get(), pos, state);
    }

    /** Debug dishes keep the original animation controller. */
    public boolean missionDish() {
        return step().startsWith("radar_") || "uploading".equals(step()) || "linked".equals(step());
    }

    public float liftTicks(float partial) {
        if (!"radar_lifting".equals(step())) {
            return switch (step()) {
                case "radar_aim", "radar_ready", "uploading", "linked" ->
                        com.myhd2.hd2objectives.core.RadarConsole.LIFT_TICKS;
                default -> 0F;
            };
        }
        // During ascent progress stores percent travelled, sampled every six server ticks.
        return progress() * 6F + (level == null ? 0F : Math.clamp(level.getGameTime() - sampledAt + partial, 0F, 6F));
    }

    private long sampledAt;

    @Override
    protected void loadAdditional(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        sampledAt = level == null ? 0L : level.getGameTime();
    }

    public float dishYaw() {
        return azimuth();
    }

    /** The dish's pitch in degrees, -90..90. */
    public float dishPitch() {
        return elevation();
    }

    /**
     * True when the dish is pointing at something.
     *
     * <p>Drives the dish's glow in the model. Not the same as "the objective is complete": the link
     * still has to hold for its configured ticks, and a dish that pulses the moment it sweeps past
     * the bearing would look broken.
     */
    public boolean isLinked() {
        return isLinkedInternal();
    }

    private boolean isLinkedInternal() {
        return super.isLinked();
    }
}
