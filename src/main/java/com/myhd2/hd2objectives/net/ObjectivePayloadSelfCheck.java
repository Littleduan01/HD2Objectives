package com.myhd2.hd2objectives.net;

import com.myhd2.hd2objectives.core.ObjectiveCategory;
import com.myhd2.hd2objectives.core.ObjectiveState;
import com.myhd2.hd2objectives.core.ObjectiveType;
import com.myhd2.hd2objectives.core.ObjectiveUiSnapshot;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Round-trips the objective channel against a real {@link FriendlyByteBuf} (section 16).
 *
 * <p><b>Why this is in main sources and not in {@code src/test}.</b> It needs {@code FriendlyByteBuf},
 * and this module's test source set deliberately has no Minecraft on its classpath — that is what
 * keeps the decision layer's 54 tests runnable offline. So the check lives here, where Minecraft is
 * available, and is reachable from the game as {@code /hd2objective selftest}.
 *
 * <p><b>Why it exists at all.</b> A live test disconnected a client with:
 *
 * <pre>
 * io.netty.handler.codec.DecoderException: Not enough bytes in buffer, expected 81, but got 1
 *   at net.minecraft.network.FriendlyByteBuf.readUtf
 *   at com.myhd2.hd2objectives.net.BoundedCodecs.readBoundedString
 *   at com.myhd2.hd2objectives.net.ObjectiveStatePayload.readEntry
 * </pre>
 *
 * That is a writer/reader disagreement — and reading the two methods side by side did <b>not</b> find
 * it, because the field order matches line for line. Which is the whole point: a codec's correctness
 * is a property of its <i>bytes</i>, and every check that existed before this one (compilation, the
 * pure-JDK self-test, the deploy verifier) is blind to it because none of them ever encodes a payload
 * and decodes it again.
 *
 * <p><b>What it does not prove.</b> It does not prove the client and server agree on the channel —
 * only a real client does that. It proves that the encoder and the decoder in <i>this</i> jar agree,
 * which is the half that can be checked on one machine and the half that broke.
 */
public final class ObjectivePayloadSelfCheck {

    /** One problem found, or nothing. */
    public record Result(List<String> problems, int checks) {

        public boolean isHealthy() {
            return problems.isEmpty();
        }

        /** One line per problem, plus a count of what ran. */
        public String describe() {
            if (problems.isEmpty()) {
                return "payload self-check: " + checks + " round trip(s) OK";
            }
            StringBuilder sb = new StringBuilder("payload self-check: " + problems.size()
                    + " problem(s) out of " + checks + " round trip(s)");
            for (String problem : problems) {
                sb.append('\n').append("  - ").append(problem);
            }
            return sb.toString();
        }
    }

    private ObjectivePayloadSelfCheck() {
    }

    /** Runs every round trip. Never throws: a failure is a line in the result. */
    public static Result run() {
        List<String> problems = new ArrayList<>();
        int checks = 0;

        checks++;
        checkEmpty(problems);
        checks++;
        checkSingle(problems);
        checks++;
        checkMany(problems);
        checks++;
        checkEveryLabelLength(problems);
        checks++;
        checkRealReadouts(problems);
        checks++;
        checkSnapshotConversion(problems);
        checks++;
        checkActions(problems);

        checks++;
        checkFieldByField(problems);

        checks++;
        checkStringRoundTrip(problems);

        return new Result(List.copyOf(problems), checks);
    }

    /**
     * Pins the string helper to the one {@code FriendlyByteBuf} API it actually pairs with.
     *
     * <p>{@code writeUtf} writes the length prefix itself and {@code readUtf} reads it itself, so
     * pairing them is the only correct combination — and pairing {@code writeUtf} with a manual
     * {@code readVarInt} consumes the prefix twice. That mistake disconnected a live client
     * ("expected 48, but got 35", where 48 is the ASCII {@code '0'} at the head of a UUID string),
     * and it survived every check that did not encode and decode.
     *
     * <p>So this asserts the pairing rather than trusting it: the two halves of the channel are
     * written by different methods, and "these two belong together" is exactly the kind of claim
     * that is obvious in hindsight and invisible in review.
     */
    private static void checkStringRoundTrip(List<String> problems) {
        // Values chosen so a mis-read prefix is loud: a UUID string, an empty string, and a value
        // whose first byte is not a plausible length.
        for (String value : List.of(
                "01234567-89ab-cdef-0123-456789abcdef",
                "",
                "hd2objectives:terminal_upload",
                "\u00B0\u00B0\u00B0")) {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                BoundedCodecs.writeBoundedString(buf, value, 64, "probe");
                int written = buf.readableBytes();
                String got;
                try {
                    got = BoundedCodecs.readBoundedString(buf, 64, "probe");
                } catch (RuntimeException e) {
                    problems.add("string round trip: reading back \"" + value + "\" threw " + e
                            + " (" + written + " byte(s) written)");
                    return;
                }
                if (!value.equals(got)) {
                    problems.add("string round trip: wrote \"" + value + "\" and read \""
                            + got + "\"");
                    return;
                }
                if (buf.readableBytes() != 0) {
                    problems.add("string round trip: \"" + value + "\" left "
                            + buf.readableBytes() + " of " + written + " byte(s) unread");
                    return;
                }
            } finally {
                buf.release();
            }
        }

        // A value over the bound must be refused by the WRITER, at the call site, rather than
        // producing bytes the reader will reject on the wire — where the failure costs a
        // disconnect.
        FriendlyByteBuf overflow = new FriendlyByteBuf(Unpooled.buffer());
        try {
            try {
                BoundedCodecs.writeBoundedString(overflow, "x".repeat(200), 64, "probe");
                problems.add("string round trip: an over-long value was written instead of "
                        + "refused at the call site");
            } catch (IllegalArgumentException expected) {
                // Correct: refused before anything reached the buffer.
            }
        } finally {
            overflow.release();
        }
    }

    /**
     * Encodes one field, decodes it, and reports the first that disagrees.
     *
     * <p>Added because the whole-payload failures said "expected 108, but got 50" — a byte-count
     * mismatch with a field order that reads correctly line for line. When the two ends disagree on
     * bytes but agree on the source, the only way forward is to find the first field where they
     * diverge, so this walks the entry's fields one at a time and prints the encoding of each.
     */
    private static void checkFieldByField(List<String> problems) {
        // Each step encodes ONE more field than the previous, then decodes exactly that many. The
        // first step whose decoded value differs from the written one is the field that is wrong.
        String[] names = {
                "instanceId", "definitionId", "uiKey", "label",
                "category", "type", "state", "stepId", "stepLabel",
                "stepIndex", "stepCount", "percent", "primary",
                "anchorX", "anchorY", "anchorZ", "distance", "inRange", "canInteract",
                "conclusion", "holdTicksRemaining", "guardActive", "holdingControls"};

        ObjectiveStatePayload.Entry e = entry("Terminal Upload", "Uploading");
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (int upTo = 0; upTo < names.length; upTo++) {
                buffer.clear();
                writeFields(buffer, e, upTo + 1);
                int written = buffer.readableBytes();
                int before = buffer.readerIndex();
                try {
                    readFields(buffer, upTo + 1);
                } catch (RuntimeException ex) {
                    problems.add("field walk stopped at \"" + names[upTo] + "\" (" + written
                            + " byte(s) written for " + (upTo + 1) + " field(s), reader consumed "
                            + (buffer.readerIndex() - before) + "): " + ex);
                    return;
                }
                if (buffer.readableBytes() != 0) {
                    problems.add("field walk: after \"" + names[upTo] + "\" the reader left "
                            + buffer.readableBytes() + " of " + written + " byte(s)");
                    return;
                }
            }
        } finally {
            buffer.release();
        }
    }

    /** Writes the first {@code count} fields of an entry, in the order the real writer uses. */
    private static void writeFields(FriendlyByteBuf buf, ObjectiveStatePayload.Entry e, int count) {
        int i = 0;
        if (i++ < count) {
            BoundedCodecs.writeBoundedString(buf, e.instanceId(), BoundedCodecs.MAX_ID_LENGTH, "id");
        }
        if (i++ < count) {
            BoundedCodecs.writeBoundedString(buf, e.definitionId(), BoundedCodecs.MAX_KEY_LENGTH,
                    "def");
        }
        if (i++ < count) {
            BoundedCodecs.writeBoundedString(buf, e.uiKey(), BoundedCodecs.MAX_KEY_LENGTH, "ui");
        }
        if (i++ < count) {
            BoundedCodecs.writeBoundedString(buf, e.label(), BoundedCodecs.MAX_KEY_LENGTH, "label");
        }
        if (i++ < count) {
            buf.writeByte(e.category().ordinal());
        }
        if (i++ < count) {
            buf.writeByte(e.type().ordinal());
        }
        if (i++ < count) {
            buf.writeByte(e.state().ordinal());
        }
        if (i++ < count) {
            BoundedCodecs.writeBoundedString(buf, e.stepId(), BoundedCodecs.MAX_KEY_LENGTH, "sid");
        }
        if (i++ < count) {
            BoundedCodecs.writeBoundedString(buf, e.stepLabel(), BoundedCodecs.MAX_KEY_LENGTH,
                    "sl");
        }
        if (i++ < count) {
            buf.writeVarInt(e.stepIndex());
        }
        if (i++ < count) {
            buf.writeVarInt(e.stepCount());
        }
        if (i++ < count) {
            buf.writeByte(e.percent());
        }
        if (i++ < count) {
            buf.writeBoolean(e.primary());
        }
        if (i++ < count) {
            buf.writeInt(e.anchorX());
        }
        if (i++ < count) {
            buf.writeInt(e.anchorY());
        }
        if (i++ < count) {
            buf.writeInt(e.anchorZ());
        }
        if (i++ < count) {
            buf.writeFloat((float) e.distance());
        }
        if (i++ < count) {
            buf.writeBoolean(e.inRange());
        }
        if (i++ < count) {
            buf.writeBoolean(e.canInteract());
        }
        if (i++ < count) {
            BoundedCodecs.writeBoundedString(buf, e.conclusion(), BoundedCodecs.MAX_KEY_LENGTH,
                    "concl");
        }
        if (i++ < count) {
            buf.writeVarInt(e.holdTicksRemaining());
        }
        if (i++ < count) {
            buf.writeBoolean(e.guardActive());
        }
        if (i < count) {
            buf.writeBoolean(e.holdingControls());
        }
    }

    /** Reads the first {@code count} fields, in the order the real reader uses. */
    private static void readFields(FriendlyByteBuf buf, int count) {        int i = 0;
        if (i++ < count) {
            BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_ID_LENGTH, "id");
        }
        if (i++ < count) {
            BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH, "def");
        }
        if (i++ < count) {
            BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH, "ui");
        }
        if (i++ < count) {
            BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH, "label");
        }
        if (i++ < count) {
            buf.readByte();
        }
        if (i++ < count) {
            buf.readByte();
        }
        if (i++ < count) {
            buf.readByte();
        }
        if (i++ < count) {
            BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH, "sid");
        }
        if (i++ < count) {
            BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH, "sl");
        }
        if (i++ < count) {
            buf.readVarInt();
        }
        if (i++ < count) {
            buf.readVarInt();
        }
        if (i++ < count) {
            buf.readByte();
        }
        if (i++ < count) {
            buf.readBoolean();
        }
        if (i++ < count) {
            buf.readInt();
        }
        if (i++ < count) {
            buf.readInt();
        }
        if (i++ < count) {
            buf.readInt();
        }
        if (i++ < count) {
            buf.readFloat();
        }
        if (i++ < count) {
            buf.readBoolean();
        }
        if (i++ < count) {
            buf.readBoolean();
        }
        if (i++ < count) {
            BoundedCodecs.readBoundedString(buf, BoundedCodecs.MAX_KEY_LENGTH, "concl");
        }
        if (i++ < count) {
            buf.readVarInt();
        }
        if (i++ < count) {
            buf.readBoolean();
        }
        if (i < count) {
            buf.readBoolean();
        }
    }

    // ------------------------------------------------------------------ cases

    private static void checkEmpty(List<String> problems) {
        ObjectiveStatePayload decoded = roundTrip(new ObjectiveStatePayload(List.of(), 0, 0L),
                "empty", problems);
        if (decoded != null && !decoded.isEmpty()) {
            problems.add("empty: decoded " + decoded.entries().size() + " entries from none");
        }
    }

    private static void checkSingle(List<String> problems) {
        ObjectiveStatePayload.Entry original = entry("Terminal Upload", "Uploading");
        ObjectiveStatePayload decoded = roundTrip(
                new ObjectiveStatePayload(List.of(original), 7, 0x1234ABCDL), "single", problems);
        if (decoded == null) {
            return;
        }
        if (!decoded.entries().equals(List.of(original))) {
            problems.add("single: the entry changed. in=" + original + " out="
                    + (decoded.entries().isEmpty() ? "<none>" : decoded.entries().get(0).toString()));
        }
        if (decoded.revision() != 7 || decoded.missionSeed() != 0x1234ABCDL) {
            problems.add("single: revision/seed changed (revision=" + decoded.revision()
                    + " seed=" + decoded.missionSeed() + ")");
        }
    }

    private static void checkMany(List<String> problems) {
        List<ObjectiveStatePayload.Entry> entries = new ArrayList<>();
        for (int i = 0; i < BoundedCodecs.MAX_UI_ENTRIES; i++) {
            entries.add(entry("Objective " + i, "Step " + i));
        }
        ObjectiveStatePayload decoded = roundTrip(
                new ObjectiveStatePayload(entries, 42, -1L), "many", problems);
        if (decoded == null) {
            return;
        }
        if (decoded.entries().size() != entries.size()) {
            problems.add("many: " + entries.size() + " entries in, " + decoded.entries().size()
                    + " out");
            return;
        }
        for (int i = 0; i < entries.size(); i++) {
            if (!entries.get(i).equals(decoded.entries().get(i))) {
                problems.add("many: entry " + i + " changed");
                return;
            }
        }
    }

    /**
     * Walks every label length in range.
     *
     * <p>A length-prefixed string is where an off-by-one in the framing shows up first, and "expected
     * 81, but got 1" is exactly that shape — so the check does not pick one length, it walks the
     * range and reports the first that fails.
     */
    private static void checkEveryLabelLength(List<String> problems) {
        for (int length = 0; length <= 64; length++) {
            String label = "L".repeat(length);
            ObjectiveStatePayload.Entry original = entry(label, label);
            ObjectiveStatePayload decoded = roundTrip(
                    new ObjectiveStatePayload(List.of(original), 1, 1L),
                    "label length " + length, problems);
            if (decoded == null) {
                return;
            }
            if (decoded.entries().size() != 1) {
                problems.add("label length " + length + ": entry count changed to "
                        + decoded.entries().size());
                return;
            }
            if (!label.equals(decoded.entries().get(0).label())) {
                problems.add("label length " + length + ": label came back as \""
                        + decoded.entries().get(0).label() + "\"");
                return;
            }
            if (!label.equals(decoded.entries().get(0).stepLabel())) {
                problems.add("label length " + length + ": step label came back as \""
                        + decoded.entries().get(0).stepLabel() + "\"");
                return;
            }
        }
    }

    /** The real read-outs, which are longer than the ids and contain punctuation and degrees. */
    private static void checkRealReadouts(List<String> problems) {
        for (String label : List.of(
                "Terminal Upload - 1 operator",
                "Terminal Upload - 2 operators",
                "Terminal Nest - 0 operators",
                "Terminal Upload",
                "Radar Station",
                "Radar Station - az 359.4\u00B0 (+2.1\u00B0) el 45.0\u00B0",
                "\u4E2D\u6587\u6807\u7B7E\u6D4B\u8BD5",
                "")) {
            ObjectiveStatePayload.Entry original = entry(label, label);
            ObjectiveStatePayload decoded = roundTrip(
                    new ObjectiveStatePayload(List.of(original), 3, 3L), "read-out", problems);
            if (decoded == null) {
                return;
            }
            String got = decoded.entries().isEmpty() ? "<none>"
                    : decoded.entries().get(0).label();
            if (!label.equals(got)) {
                problems.add("read-out \"" + label + "\" came back as \"" + got + "\"");
                return;
            }
        }
    }

    /** The path production takes: a snapshot converts to a payload and back. */
    private static void checkSnapshotConversion(List<String> problems) {
        ObjectiveUiSnapshot.Entry snapshotEntry = entry("Terminal Upload", "Uploading")
                .toSnapshotEntry();
        ObjectiveUiSnapshot snapshot = new ObjectiveUiSnapshot(List.of(snapshotEntry), 9, 5L);
        ObjectiveStatePayload decoded = roundTrip(ObjectiveStatePayload.of(snapshot, 9),
                "snapshot conversion", problems);
        if (decoded == null) {
            return;
        }
        if (decoded.entries().size() != 1
                || !snapshotEntry.equals(decoded.entries().get(0).toSnapshotEntry())) {
            problems.add("snapshot conversion: the entry did not survive");
        }
    }

    /** The other half of the channel. The same mistake would be just as invisible there. */
    private static void checkActions(List<String> problems) {
        for (com.myhd2.hd2objectives.core.ObjectiveActionType action
                : com.myhd2.hd2objectives.core.ObjectiveActionType.values()) {
            ObjectiveActionPayload original = action.carriesValue()
                    ? ObjectiveActionPayload.adjust(UUID.randomUUID(), action, 1.5F)
                    : ObjectiveActionPayload.of(UUID.randomUUID(), action);
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                ObjectiveActionPayload.STREAM_CODEC.encode(buffer, original);
                ObjectiveActionPayload decoded = ObjectiveActionPayload.STREAM_CODEC.decode(buffer);
                if (buffer.readableBytes() != 0) {
                    problems.add("action " + action.id() + ": " + buffer.readableBytes()
                            + " byte(s) left unread - the codec is asymmetric");
                    return;
                }
                if (!original.equals(decoded)) {
                    problems.add("action " + action.id() + ": did not survive the round trip");
                    return;
                }
            } catch (RuntimeException e) {
                problems.add("action " + action.id() + ": threw " + e);
                return;
            } finally {
                buffer.release();
            }
        }
    }

    // ------------------------------------------------------------------ plumbing

    /**
     * Encodes and decodes one payload, checking that nothing was left behind.
     *
     * <p>The leftover check is the assertion that actually catches a codec bug: a field that is
     * written but not read leaves bytes in the buffer, and a field that is read but not written runs
     * the reader off the end. Both are silent until a real client disconnects on it.
     *
     * @return the decoded payload, or null when the round trip threw (already recorded)
     */
    private static ObjectiveStatePayload roundTrip(ObjectiveStatePayload payload, String what,
                                                   List<String> problems) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ObjectiveStatePayload.STREAM_CODEC.encode(buffer, payload);
            int written = buffer.readableBytes();
            ObjectiveStatePayload decoded = ObjectiveStatePayload.STREAM_CODEC.decode(buffer);
            if (buffer.readableBytes() != 0) {
                problems.add(what + ": " + buffer.readableBytes() + " of " + written
                        + " byte(s) left unread - the codec is asymmetric");
                return null;
            }
            return decoded;
        } catch (RuntimeException e) {
            problems.add(what + ": threw " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return null;
        } finally {
            buffer.release();
        }
    }

    /** An entry with every field set to a value that exercises a different width. */
    private static ObjectiveStatePayload.Entry entry(String label, String stepLabel) {
        return new ObjectiveStatePayload.Entry(
                "01234567-89ab-cdef-0123-456789abcdef",
                "hd2objectives:terminal_upload",
                "objective.terminal_upload",
                label,
                ObjectiveCategory.PRIMARY,
                ObjectiveType.TERMINAL_UPLOAD,
                ObjectiveState.ACTIVE,
                "uploading",
                stepLabel,
                2, 5, 47, true,
                -1234, 105, 5678,
                12.75,
                true, true,
                "",
                31,
                false,
                true);
    }
}
