package com.myhd2.hd2objectives.net;

import com.myhd2.hd2objectives.core.ObjectiveActionType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * Client -&gt; server: one objective action intent.
 *
 * <p><b>What this payload cannot say.</b> It carries no progress, no completion, no alignment flag,
 * no timer and no reward — section 14 lists those as things a client may not decide, and the
 * cleanest way to enforce a prohibition is to give the channel no word for it. Even the numeric
 * field is only meaningful for {@link ObjectiveActionType#ADJUST_AZIMUTH} and
 * {@link ObjectiveActionType#ADJUST_ELEVATION}, and the server re-derives the resulting angle from
 * its own state: the client sends a <i>step</i>, never a position.
 *
 * <p><b>What is checked here, in the codec.</b> Length and numeric range only — the two things
 * that have to be checked before an allocation happens. Everything else section 15 lists
 * (does the instance exist, is the player in the same world, is the player alive, is it in range,
 * is the state right, is this step legal, is the rate exceeded) needs server state and therefore
 * belongs in {@code ObjectiveActionHandler}, where each check has its own rejection reason so a
 * live test can see which one fired.
 *
 * <p>The steps are sent one per packet rather than a held-key bitmask: a held key produces a
 * bounded, rate-limited stream, and a bitmask would need a second rate limiter for its edges.
 */
public record ObjectiveActionPayload(UUID instanceId, ObjectiveActionType action, float value, long sequence, int step)
        implements CustomPacketPayload {

    public ObjectiveActionPayload(UUID id,ObjectiveActionType action,float value) { this(id,action,value,0,0); }
    public static final ResourceLocation TYPE_ID = BoundedCodecs.id("objective_action");

    public static final CustomPacketPayload.Type<ObjectiveActionPayload> TYPE =
            new CustomPacketPayload.Type<>(TYPE_ID);

    public static final StreamCodec<FriendlyByteBuf, ObjectiveActionPayload> STREAM_CODEC =
            StreamCodec.of(ObjectiveActionPayload::write, ObjectiveActionPayload::read);

    /** An action with no numeric argument. */
    public static ObjectiveActionPayload of(UUID instanceId, ObjectiveActionType action) {
        return new ObjectiveActionPayload(instanceId, action, 0.0F);
    }

    /**
     * A radar adjustment. The magnitude is clamped here as well as validated: a client that
     * legitimately wants "one step" but computed it from a frame delta should not be disconnected
     * for sending 1.5000001.
     */
    public static ObjectiveActionPayload adjust(UUID instanceId, ObjectiveActionType action,
                                                float step) {
        float bounded = Float.isFinite(step) ? step : 0.0F;
        bounded = Math.max(-BoundedCodecs.MAX_ADJUST_STEP,
                Math.min(BoundedCodecs.MAX_ADJUST_STEP, bounded));
        return new ObjectiveActionPayload(instanceId, action, bounded);
    }

    public ObjectiveActionPayload {
        if (sequence<0 || step<0 || sequence==0 && step!=0 || sequence!=0 && action!=ObjectiveActionType.ENGAGE)
            throw new IllegalArgumentException("invalid operation input");
        if (instanceId == null) {
            throw new IllegalArgumentException("an objective action needs an instance id");
        }
        if (action == null) {
            throw new IllegalArgumentException("an objective action needs an action type");
        }
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("the action value must be finite");
        }
        if (action.isSessionVerb() && value != 0.0F) {
            // A session verb carrying a number is either a client bug or an attempt to smuggle a
            // value into a verb the server does not read one from. Refuse it at construction so it
            // cannot be sent at all.
            throw new IllegalArgumentException("action " + action.id()
                    + " takes no numeric argument");
        }
        if (action.isContinuous() && Math.abs(value) > BoundedCodecs.MAX_ADJUST_STEP) {
            throw new IllegalArgumentException("action " + action.id() + " step " + value
                    + " exceeds the " + BoundedCodecs.MAX_ADJUST_STEP + " degree limit");
        }
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void write(FriendlyByteBuf buf, ObjectiveActionPayload payload) {
        buf.writeUUID(payload.instanceId());
        buf.writeByte(payload.action().ordinal());
        buf.writeFloat(payload.value());
        if(payload.sequence>0)buf.writeLong(payload.sequence).writeInt(payload.step);
    }

    private static ObjectiveActionPayload read(FriendlyByteBuf buf) {
        UUID instanceId = buf.readUUID();
        int actionId = buf.readByte();
        ObjectiveActionType action;
        try {
            action = ObjectiveActionType.fromWireId(actionId);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("objective action: " + e.getMessage(), e);
        }
        float value = buf.readFloat();
        if (!Float.isFinite(value) || Math.abs(value) > BoundedCodecs.MAX_ADJUST_STEP) {
            throw new IllegalArgumentException("objective action value " + value
                    + " is outside \u00B1" + BoundedCodecs.MAX_ADJUST_STEP);
        }
        if (action.isSessionVerb() && value != 0.0F) {
            throw new IllegalArgumentException("objective action " + action.id()
                    + " arrived carrying " + value);
        }
        if(buf.readableBytes()==12)
            return new ObjectiveActionPayload(instanceId,action,value,buf.readLong(),buf.readInt());
        if(buf.readableBytes()!=0)throw new IllegalArgumentException("objective action tail");
        return new ObjectiveActionPayload(instanceId, action, value);
    }

    public String describe() {
        return action.id() + (action.carriesValue()
                ? " " + String.format(java.util.Locale.ROOT, "%+.2f", value) : "")
                + " -> " + instanceId.toString().substring(0, 8);
    }
}
