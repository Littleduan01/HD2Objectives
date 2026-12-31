package com.myhd2.hd2objectives.net;

import com.myhd2.hd2objectives.HD2Objectives;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

/**
 * Bounded wire primitives.
 *
 * <p>Section 15 requires every client payload to be checked for length and numeric range, and
 * section 4.2 lists unbounded allocation as something that must be prevented. The place to do both
 * is inside the codec: by the time a handler sees a payload it has already been parsed, so a length
 * check in the handler is a check that runs <i>after</i> the allocation it was supposed to prevent.
 *
 * <p>Every string on this channel is written as a varint-prefixed UTF-8 blob with a hard ceiling,
 * so a truncated or over-long packet fails during decode — one exception at the network boundary
 * rather than an attacker-chosen allocation on the server heap.
 *
 * <p>This class deliberately does <b>not</b> try to be a general codec library. It exists so that
 * the two payloads have exactly one place where a length is decided.
 */
public final class BoundedCodecs {

    /** Longest instance id string this channel accepts. A UUID string is 36 characters. */
    public static final int MAX_ID_LENGTH = 64;

    /** Longest UI key / definition id / step id string this channel accepts. */
    public static final int MAX_KEY_LENGTH = 128;

    /** Hard ceiling on the adjust value a client may send on one packet, in degrees. */
    public static final float MAX_ADJUST_STEP = 5.0F;

    /**
     * Hard ceiling on a whole response payload, in bytes.
     *
     * <p>Not enforced by {@code FriendlyByteBuf} — enforced by construction: the entry count is
     * bounded by {@link #MAX_UI_ENTRIES} and every field has a fixed or bounded size. The constant
     * exists so the budget is written down rather than implied, and so the report can quote it.
     */
    public static final int MAX_RESPONSE_BYTES = 8192;

    /**
     * Hard ceiling on how many objectives one snapshot may carry.
     *
     * <p>Matches {@code ObjectiveRegistry.MAX_OBJECTIVES_PER_MISSION}. A status payload is sent to
     * every player, so an unbounded entry count is an amplification vector: one objective created
     * by a command would become N packets each of size O(N).
     */
    public static final int MAX_UI_ENTRIES = 64;

    private BoundedCodecs() {
    }

    /** A namespaced id inside this mod's namespace. */
    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(HD2Objectives.MOD_ID, path);
    }

    /**
     * Writes one UTF-8 string, rejecting an over-long value before the buffer is touched.
     *
     * <p><b>The bound is measured in bytes, not characters.</b> {@code Utf8String.write} prefixes the
     * payload with a <i>byte count</i>, and {@code Utf8String.read} compares that count against
     * {@code utf8MaxBytes(maxLength)} — a byte budget derived from the character limit. A check that
     * only counted characters would let a string of multi-byte characters through and fail on the
     * wire instead of at the call site.
     */
    public static void writeBoundedString(FriendlyByteBuf buf, String value, int maxLength,
                                          String what) {
        if (value == null) {
            // An absent string is an empty one. The wire format has no null, and inventing one
            // (a negative length, say) would be a second spelling of "nothing".
            buf.writeUtf("", maxLength);
            return;
        }
        int bytes = utf8Length(value);
        if (bytes > utf8MaxBytes(maxLength)) {
            throw new IllegalArgumentException(what + " is " + bytes + " UTF-8 bytes ("
                    + value.length() + " characters), over the " + maxLength
                    + "-character limit");
        }
        buf.writeUtf(value, maxLength);
    }

    /**
     * Reads one UTF-8 string.
     *
     * <p><b>One call, not two.</b> {@code FriendlyByteBuf.writeUtf} writes the length prefix itself
     * and {@code readUtf} reads it itself, so a reader that also calls {@code readVarInt()} consumes
     * the prefix twice — the second read lands on the string's first byte and the "length" becomes
     * whatever that byte happens to be. That was a real bug here and it disconnected a live client:
     *
     * <pre>
     * Not enough bytes in buffer, expected 48, but got 35
     * </pre>
     *
     * where 48 is the ASCII {@code '0'} — the first character of a UUID string — being read as a
     * length. The bounds enforcement lives in {@code Utf8String.read}, which rejects an over-long
     * declaration <i>before</i> allocating and rejects an over-long decoded string after; this method
     * only has to not get in its way.
     */
    public static String readBoundedString(FriendlyByteBuf buf, int maxLength, String what) {
        try {
            return buf.readUtf(maxLength);
        } catch (RuntimeException e) {
            // Re-thrown with the field's name attached: the buffer's own message is accurate but
            // anonymous, and "which field" is the first question anybody asks.
            throw new IllegalArgumentException(what + ": " + e.getMessage(), e);
        }
    }

    /** The UTF-8 byte length of a string, without allocating the encoded array. */
    private static int utf8Length(String value) {
        int bytes = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < value.length()
                    && Character.isLowSurrogate(value.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    /**
     * The byte budget {@code Utf8String} derives from a character limit.
     *
     * <p>Mirrors {@code ByteBufUtil.utf8MaxBytes} — three bytes per character — so the writer's
     * rejection matches the reader's. Kept as a named method rather than inlined so the two sides of
     * the bound are visibly the same number.
     */
    private static int utf8MaxBytes(int maxCharacters) {
        return maxCharacters * 3;
    }

    /**
     * A codec for a bounded string.
     *
     * <p>{@code StreamCodec.of} rather than {@code ofMember}: the latter would need a getter and a
     * setter on a record, and these strings are carried inside larger records whose codecs are
     * written explicitly. Explicit is what section 16 asks for — the protocol stays small and
     * readable, and a reviewer can see every field's bound without following a generic helper.
     */
    public static StreamCodec<FriendlyByteBuf, String> boundedString(int maxLength, String what) {
        return StreamCodec.of(
                (buf, value) -> writeBoundedString(buf, value, maxLength, what),
                buf -> readBoundedString(buf, maxLength, what));
    }

    /** A codec for an enum carried as one byte, rejected when the wire id is out of range. */
    public static <E extends Enum<E>> StreamCodec<FriendlyByteBuf, E> enumCodec(E[] values,
                                                                                String what) {
        return StreamCodec.of(
                (buf, value) -> buf.writeByte(value.ordinal()),
                buf -> {
                    int raw = buf.readByte();
                    if (raw < 0 || raw >= values.length) {
                        throw new IllegalArgumentException(what + " wire id " + raw
                                + " is out of range 0.." + (values.length - 1));
                    }
                    return values[raw];
                });
    }

    /** A percentage carried as one byte in {@code 0..100}. */
    public static StreamCodec<FriendlyByteBuf, Integer> percentCodec(String what) {
        return StreamCodec.of(
                (buf, value) -> buf.writeByte(value),
                buf -> {
                    int raw = buf.readByte() & 0xFF;
                    if (raw > 100) {
                        throw new IllegalArgumentException(what + " is " + raw
                                + "%, outside 0..100");
                    }
                    return raw;
                });
    }

    /** A boolean carried as the single byte the wire format already uses. */
    public static StreamCodec<FriendlyByteBuf, Boolean> booleanCodec() {
        return StreamCodec.of(FriendlyByteBuf::writeBoolean, FriendlyByteBuf::readBoolean);
    }
}
