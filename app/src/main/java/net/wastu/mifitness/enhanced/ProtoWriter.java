package net.wastu.mifitness.enhanced;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Minimal proto2/proto3 wire encoder for Xiaomi Band 10 commands (2/59 vibration, 20/x, 22/0). */
final class ProtoWriter {

    private static final int TYPE_SYSTEM = 2;
    private static final int SUB_VIBRATION_PLAY = 59;
    private static final int F_COMMAND_SYSTEM = 4;
    private static final int F_SYS_PLAY = 41;
    private static final int MAX_SEGMENTS = 50;
    private static final int MAX_SEGMENT_MS = 5_000;
    private static final int MAX_TOTAL_MS = 10_000;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    ProtoWriter uint(int field, long value) {
        tag(field, 0);
        varint(value);
        return this;
    }

    ProtoWriter bool(int field, boolean value) {
        return uint(field, value ? 1L : 0L);
    }

    ProtoWriter bytes(int field, byte[] value) {
        tag(field, 2);
        varint(value.length);
        out.write(value, 0, value.length);
        return this;
    }

    ProtoWriter string(int field, String value) {
        return bytes(field, value.getBytes(StandardCharsets.UTF_8));
    }

    ProtoWriter message(int field, ProtoWriter sub) {
        return bytes(field, sub.toByteArray());
    }

    byte[] toByteArray() {
        return out.toByteArray();
    }

    private void tag(int field, int wireType) {
        varint(((long) field << 3) | wireType);
    }

    private void varint(long v) {
        while ((v & ~0x7fL) != 0L) {
            out.write((int) ((v & 0x7fL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    /**
     * Command 2/59 (System.41 VibrationPlay): alternating on/off durations in ms starting with on.
     * Omits Segment.strength (field 3) because its unit/range is unconfirmed on Band 10.
     */
    static byte[] vibrationPlay(List<Integer> durationsMs) {
        if (durationsMs == null || durationsMs.isEmpty() || durationsMs.size() > MAX_SEGMENTS) {
            throw new IllegalArgumentException("Invalid segment count");
        }
        long total = 0;
        ProtoWriter play = new ProtoWriter();
        for (int i = 0; i < durationsMs.size(); i++) {
            int ms = durationsMs.get(i);
            if (ms < 1 || ms > MAX_SEGMENT_MS) {
                throw new IllegalArgumentException("Segment ms out of range: " + ms);
            }
            total += ms;
            play.message(1, new ProtoWriter().bool(1, (i % 2) == 0).uint(2, ms));
        }
        if (total > MAX_TOTAL_MS) {
            throw new IllegalArgumentException("Total ms > " + MAX_TOTAL_MS);
        }
        return new ProtoWriter()
                .uint(1, TYPE_SYSTEM)
                .uint(2, SUB_VIBRATION_PLAY)
                .message(F_COMMAND_SYSTEM, new ProtoWriter().message(F_SYS_PLAY, play))
                .toByteArray();
    }
}
