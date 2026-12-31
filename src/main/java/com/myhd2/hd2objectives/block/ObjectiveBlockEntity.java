package com.myhd2.hd2objectives.block;

import com.myhd2.hd2objectives.HD2ObjectiveBlockEntities;
import com.myhd2.hd2objectives.server.ObjectiveDirectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Base for the three objective structures.
 *
 * <p><b>What a block entity is allowed to hold.</b> An instance id as a string, a node id, and a
 * small amount of display state. Never an objective reference: a block entity outlives a mission
 * (its chunk can be saved and the world reloaded long after the mission ended), so a stored
 * reference would be a world reference by proxy -which section 7 forbids, and which would be a
 * memory leak in a shape that is genuinely hard to see.
 *
 * <p><b>Finding your objective.</b> Every tick-time lookup goes through the registry's external-key
 * index, keyed by the block position. The block entity does not maintain its own back-reference
 * because it cannot: it does not know when its objective dies. The registry does, and it removes
 * the entry on release, so a stale lookup returns null rather than a released instance.
 *
 * <p><b>Why the display fields are synced at all.</b> Section 48 asks for a simple screen or light
 * on the terminal and for the radar's mechanical rotation to be driven by azimuth and elevation.
 * Both need the value on the client, and both are a handful of bytes -so they are sent with the
 * block-entity update packet rather than through the objective channel. The objective channel
 * carries the tracker, not the geometry.
 */
public abstract class ObjectiveBlockEntity extends BlockEntity {

    private static final String KEY_OBJECTIVE = "ObjectiveId";
    private static final String KEY_SHORT = "ObjectiveShort";
    private static final String KEY_NODE = "NodeId";
    private static final String KEY_PROGRESS = "Progress";
    private static final String KEY_STEP = "Step";
    private static final String KEY_STATE = "ObjState";
    private static final String KEY_AZIMUTH = "Azimuth";
    private static final String KEY_ELEVATION = "Elevation";
    private static final String KEY_LINKED = "Linked";
    private static final String KEY_HEALTH_BP = "HealthBp";

    private String objectiveId = "";
    private String objectiveShort = "";
    private String nodeId = "";
    private int progress;
    private String step = "";
    private String objectiveState = "";
    private float azimuth;
    private float elevation;
    private boolean linked;
    /** Node health in basis points (0..10000); an int so the NBT holds no floating point drift. */
    private int healthBasisPoints = 10000;

    protected ObjectiveBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    // ------------------------------------------------------------------ binding

    /** Binds this block to an objective. Called once, at placement. */
    public void bindObjective(String instanceId, String shortId) {
        this.objectiveId = instanceId == null ? "" : instanceId;
        this.objectiveShort = shortId == null ? "" : shortId;
        setChanged();
        sync();
    }

    /**
     * Binds a nest node to its objective and to its node id.
     *
     * <p>Named {@code bindNode} rather than a second {@code bindObjective}: the two signatures
     * {code (String, String)} would be identical, which the compiler rejects - and more importantly
     * two identically-typed setters for different meanings is a call site nobody can read.
     */
    public void bindNode(String instanceId, String nodeId) {
        this.objectiveId = instanceId == null ? "" : instanceId;
        this.nodeId = nodeId == null ? "" : nodeId;
        setChanged();
        sync();
    }

    public String objectiveId() {
        return objectiveId;
    }

    public String objectiveShort() {
        return objectiveShort;
    }

    public String nodeId() {
        return nodeId;
    }

    public boolean isBound() {
        return !objectiveId.isEmpty();
    }

    /**
     * True when the objective this block belongs to is still live.
     *
     * <p>Read through the mission registry rather than cached, so a block left behind by a mission
     * that ended reports "orphaned" instead of claiming an objective that no longer exists.
     */
    public boolean isObjectiveLive() {
        if (!(level instanceof ServerLevel server) || objectiveId.isEmpty()) {
            return false;
        }
        var director = ObjectiveDirectors.peek(server);
        if (director == null) {
            return false;
        }
        try {
            return director.registry().contains(java.util.UUID.fromString(objectiveId));
        } catch (IllegalArgumentException e) {
            // A hand-edited or corrupted id. Reporting "not live" is the honest answer; the block
            // is then a harmless orphan the player can mine.
            return false;
        }
    }

    // ------------------------------------------------------------------ display state

    public void setProgress(int percent, String stepId, String stateName) {
        int clamped = Math.max(0, Math.min(100, percent));
        boolean changed = clamped != progress
                || !java.util.Objects.equals(stepId, step)
                || !java.util.Objects.equals(stateName, objectiveState);
        if (!changed) {
            // Nothing to send. Section 16's rule about not pushing per tick applies to the block
            // entity channel too: a terminal uploading for 400 ticks would otherwise broadcast 400
            // identical updates to every nearby client.
            return;
        }
        this.progress = clamped;
        this.step = stepId == null ? "" : stepId;
        this.objectiveState = stateName == null ? "" : stateName;
        setChanged();
        sync();
    }

    public int progress() {
        return progress;
    }

    public String step() {
        return step;
    }

    public String objectiveState() {
        return objectiveState;
    }

    public void setAttitude(float azimuthDegrees, float elevationDegrees, boolean isLinked) {
        float a = (float) com.myhd2.hd2objectives.core.AngleMath.wrapAzimuth(azimuthDegrees);
        float e = (float) com.myhd2.hd2objectives.core.AngleMath.clampElevation(elevationDegrees);
        if (Math.abs(a - azimuth) < 0.25F && Math.abs(e - elevation) < 0.25F && isLinked == linked) {
            // A quarter of a degree is below what a Minecraft model can show and above the jitter
            // of a float round-trip, so this drops the redundant updates without ever making the
            // dish look stuck.
            return;
        }
        this.azimuth = a;
        this.elevation = e;
        this.linked = isLinked;
        setChanged();
        sync();
    }

    public float azimuth() {
        return azimuth;
    }

    public float elevation() {
        return elevation;
    }

    public boolean isLinked() {
        return linked;
    }

    public void setHealthRatio(double ratio) {
        int bp = (int) Math.round(Math.max(0.0, Math.min(1.0, ratio)) * 10000.0);
        if (bp == healthBasisPoints) {
            return;
        }
        healthBasisPoints = bp;
        setChanged();
        sync();
    }

    public double healthRatio() {
        return healthBasisPoints / 10000.0;
    }

    /** True when this node has been destroyed. The client uses it to pick a broken model. */
    public boolean isDestroyed() {
        return healthBasisPoints <= 0;
    }

    // ------------------------------------------------------------------ persistence

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (!objectiveId.isEmpty()) {
            tag.putString(KEY_OBJECTIVE, objectiveId);
        }
        if (!objectiveShort.isEmpty()) {
            tag.putString(KEY_SHORT, objectiveShort);
        }
        if (!nodeId.isEmpty()) {
            tag.putString(KEY_NODE, nodeId);
        }
        if (progress != 0) {
            tag.putInt(KEY_PROGRESS, progress);
        }
        if (!step.isEmpty()) {
            tag.putString(KEY_STEP, step);
        }
        if (!objectiveState.isEmpty()) {
            tag.putString(KEY_STATE, objectiveState);
        }
        if (azimuth != 0.0F) {
            tag.putFloat(KEY_AZIMUTH, azimuth);
        }
        if (elevation != 0.0F) {
            tag.putFloat(KEY_ELEVATION, elevation);
        }
        if (linked) {
            tag.putBoolean(KEY_LINKED, true);
        }
        if (healthBasisPoints != 10000) {
            tag.putInt(KEY_HEALTH_BP, healthBasisPoints);
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        objectiveId = tag.getString(KEY_OBJECTIVE);
        objectiveShort = tag.getString(KEY_SHORT);
        nodeId = tag.getString(KEY_NODE);
        progress = tag.getInt(KEY_PROGRESS);
        step = tag.getString(KEY_STEP);
        objectiveState = tag.getString(KEY_STATE);
        azimuth = tag.getFloat(KEY_AZIMUTH);
        elevation = tag.getFloat(KEY_ELEVATION);
        linked = tag.getBoolean(KEY_LINKED);
        healthBasisPoints = tag.contains(KEY_HEALTH_BP) ? tag.getInt(KEY_HEALTH_BP) : 10000;
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        saveAdditional(tag, registries);
        return tag;
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    /** Pushes the current state to nearby clients. Called only when something actually changed. */
    protected void sync() {
        if (level instanceof ServerLevel server) {
            server.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }
}
