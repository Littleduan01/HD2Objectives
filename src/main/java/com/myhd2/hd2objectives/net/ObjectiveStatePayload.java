package com.myhd2.hd2objectives.net;

import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveType;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * Server -&gt; client: the objective tracker.
 *
 * <p>Carries what the HUD draws and what the marker needs, and nothing else. It is sent on a state
 * change, a meaningful progress change or an interaction open/close (section 16) — never per tick —
 * and it is also the answer to a late join (section 43): a player who logs in mid-mission receives
 * exactly this, which is why there is one type for "tracker update" and "snapshot" rather than two.
 *
 * <p><b>Why the revision counter.</b> The client applies a snapshot only when its revision is
 * newer than the last one it applied. A tracker update that overtakes a late-join snapshot on the
 * wire would otherwise leave the client showing an older state until the next event, which is
 * precisely the kind of stale HUD that makes a live test report a bug that is not there.
 *
 * <p>The entry count is bounded by {@link BoundedCodecs#MAX_UI_ENTRIES} on both the write and the
 * read side. A writer that somehow produced more is a bug in the server, and it should fail loudly
 * rather than send a payload the client will refuse.
 */
public record ObjectiveStatePayload(List<Entry> entries, int revision, long missionSeed)
        implements CustomPacketPayload {

    public static final ResourceLocation TYPE_ID = BoundedCodecs.id("objective_state");

    public static final CustomPacketPayload.Type<ObjectiveStatePayload> TYPE =
            new CustomPacketPayload.Type<>(TYPE_ID);

    /** One objective's HUD fields, plus the marker distance for this specific player. */
    public record Entry(String instanceId, String definitionId, String uiKey, String label,
                        ObjectiveCategory category, ObjectiveType type, ObjectiveState state,
                        String stepId, String stepLabel, int stepIndex, int stepCount, int percent,
                        boolean primary, int anchorX, int anchorY, int anchorZ, double distance,
                        boolean inRange, boolean canInteract, String conclusion,
                        int holdTicksRemaining, boolean guardActive, boolean holdingControls) {

        public ObjectiveUiSnapshot.Entry toSnapshotEntry() {
            return new ObjectiveUiSnapshot.Entry(instanceId, definitionId, uiKey, label, category,
                    type, state, stepId, stepLabel, stepIndex, stepCount, percent, primary,
                    anchorX, anchorY, anchorZ, distance, inRange, canInteract, conclusion,
                    holdTicksRemaining, guardActive, holdingControls);
        }

        public static Entry fromSnapshotEntry(ObjectiveUiSnapshot.Entry e) {
            return new Entry(e.instanceId(), e.definitionId(), e.uiKey(), e.label(), e.category(),
                    e.type(), e.state(), e.stepId(), e.stepLabel(), e.stepIndex(), e.stepCount(),
                    e.percent(), e.primary(), e.anchorX(), e.anchorY(), e.anchorZ(), e.distance(),
                    e.inRange(), e.canInteract(), e.conclusion(), e.holdTicksRemaining(),
                    e.guardActive(), e.holdingControls());
        }
    }

    public static final StreamCodec<FriendlyByteBuf, ObjectiveStatePayload> STREAM_CODEC =
            StreamCodec.of(ObjectiveStatePayload::write, ObjectiveStatePayload::read);

    public ObjectiveStatePayload {
        if (entries == null) {
            entries = List.of();
        }
        if (entries.size() > BoundedCodecs.MAX_UI_ENTRIES) {
            throw new IllegalArgumentException("a tracker payload may carry at most "
                    + BoundedCodecs.MAX_UI_ENTRIES + " entries but was given " + entries.size());
        }
        entries = List.copyOf(entries);
        if (revision < 0) {
            throw new IllegalArgumentException("the revision must not be negative");
        }
    }

    /** Builds a payload from a snapshot, already distance-stamped for one player. */
    public static ObjectiveStatePayload of(ObjectiveUiSnapshot snapshot, int revision) {
        List<Entry> out = new ArrayList<>(snapshot.entries().size());
        for (ObjectiveUiSnapshot.Entry e : snapshot.entries()) {
            if (out.size() >= BoundedCodecs.MAX_UI_ENTRIES) {
                break;
            }
            out.add(Entry.fromSnapshotEntry(e));
        }
        return new ObjectiveStatePayload(out, revision, snapshot.missionSeed());
    }

    public ObjectiveUiSnapshot toSnapshot() {
        List<ObjectiveUiSnapshot.Entry> out = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            out.add(e.toSnapshotEntry());
        }
        return new ObjectiveUiSnapshot(out, revision, missionSeed);
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * Writes one entry.
     *
     * <p>Field order is the order of the record, read top to bottom against the reader below. The
     * two are kept adjacent on purpose: a field added to the record but not to both methods is the
     * classic protocol bug, and it is invisible until a client and a server built from different
     * commits meet.
     */
    private static void writeEntry(FriendlyByteBuf buf, Entry e) {
        BoundedCodecs.writeBoundedString(buf, e.instanceId(), BoundedCodecs.MAX_ID_LENGTH,
                "instance id");
        BoundedCodecs.writeBoundedString(buf, e.definitionId(), BoundedCodecs.MAX_KEY_LENGTH,
                "definition id");
        BoundedCodecs.writeBoundedString(buf, e.uiKey(), BoundedCodecs.MAX_KEY_LENGTH, "ui key");
        BoundedCodecs.writeBoundedString(buf, e.label(), BoundedCodecs.MAX_KEY_LENGTH, "label");
        buf.writeByte(e.category().ordinal());
        buf.writeByte(e.type().ordinal());
        buf.writeByte(e.state().ordinal());
        BoundedCodecs.writeBoundedString(buf, e.stepId(), BoundedCodecs.MAX_KEY_LENGTH, "step id");
        BoundedCodecs.writeBoundedString(buf, e.stepLabel(), BoundedCodecs.MAX_KEY_LENGTH,
                "step label");
        buf.writeVarInt(e.stepIndex());
        buf.writeVarInt(e.stepCount());
        buf.writeByte(e.percent());
        buf.writeBoolean(e.primary());
        buf.writeInt(e.anchorX());
        buf.writeInt(e.anchorY());
        buf.writeInt(e.anchorZ());
        buf.writeFloat((float) e.distance());
        buf.writeBoolean(e.inRange());
        buf.writeBoolean(e.canInteract());
        BoundedCodecs.writeBoundedString(buf, e.conclusion(), BoundedCodecs.MAX_KEY_LENGTH,
                "conclusion");
        buf.writeVarInt(e.holdTicksRemaining());
        buf.writeBoolean(e.guardActive());
        buf.writeBoolean(e.holdingControls());
    }

    private static Entry readEntry(FriendlyByteBuf buf) {
        String instanceId = BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_ID_LENGTH,
                "instance id");
        String definitionId = BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH,
                "definition id");
        String uiKey = BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH, "ui key");
        String label = BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH, "label");
        ObjectiveCategory category = readEnum(buf, ObjectiveCategory.values(), "category");
        ObjectiveType type = readEnum(buf, ObjectiveType.values(), "type");
        ObjectiveState state = readEnum(buf, ObjectiveState.values(), "state");
        String stepId = BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH,
                "step id");
        String stepLabel = BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH,
                "step label");
        int stepIndex = buf.readVarInt();
        int stepCount = buf.readVarInt();
        int percent = buf.readByte() & 0xFF;
        if (percent > 100) {
            throw new IllegalArgumentException("progress " + percent + "% is outside 0..100");
        }
        boolean primary = buf.readBoolean();
        int anchorX = buf.readInt();
        int anchorY = buf.readInt();
        int anchorZ = buf.readInt();
        double distance = buf.readFloat();
        boolean inRange = buf.readBoolean();
        boolean canInteract = buf.readBoolean();
        String conclusion = BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH,
                "conclusion");
        int holdRemaining = buf.readVarInt();
        boolean guardActive = buf.readBoolean();
        boolean holdingControls = buf.readBoolean();
        if (stepIndex < 0 || stepCount <= 0 || stepIndex >= stepCount) {
            throw new IllegalArgumentException("step position " + stepIndex + "/" + stepCount
                    + " is not a valid cursor");
        }
        return new Entry(instanceId, definitionId, uiKey, label, category, type, state, stepId,
                stepLabel, stepIndex, stepCount, percent, primary, anchorX, anchorY, anchorZ,
                distance, inRange, canInteract, conclusion, holdRemaining, guardActive,
                holdingControls);
    }

    private static <E extends Enum<E>> E readEnum(FriendlyByteBuf buf, E[] values, String what) {
        int raw = buf.readByte();
        if (raw < 0 || raw >= values.length) {
            throw new IllegalArgumentException(what + " wire id " + raw + " is out of range 0.."
                    + (values.length - 1));
        }
        return values[raw];
    }

    private static void write(FriendlyByteBuf buf, ObjectiveStatePayload payload) {
        buf.writeVarInt(payload.entries().size());
        for (Entry e : payload.entries()) {
            writeEntry(buf, e);
        }
        buf.writeVarInt(payload.revision());
        buf.writeLong(payload.missionSeed());
    }

    private static ObjectiveStatePayload read(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > BoundedCodecs.MAX_UI_ENTRIES) {
            throw new IllegalArgumentException("tracker payload declares " + count
                    + " entries, over the " + BoundedCodecs.MAX_UI_ENTRIES + " limit");
        }
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entries.add(readEntry(buf));
        }
        int revision = buf.readVarInt();
        long seed = buf.readLong();
        return new ObjectiveStatePayload(entries, revision, seed);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** The entry for one objective, or null. */
    public Entry find(String instanceId) {
        if (instanceId == null) {
            return null;
        }
        for (Entry e : entries) {
            if (e.instanceId().equals(instanceId)) {
                return e;
            }
        }
        return null;
    }
}
