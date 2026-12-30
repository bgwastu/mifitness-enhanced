package net.wastu.mifitness.enhanced;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Minimal zero-dependency protobuf wire reader and schema-less dumper for Maps Wear OS payloads.
 */
final class ProtoReader {

    static final int WIRE_VARINT = 0;
    static final int WIRE_I64 = 1;
    static final int WIRE_LEN = 2;
    static final int WIRE_I32 = 5;

    static final class Field {
        final int number;
        final int wire;
        final long varint;
        final long fixed64;
        final int fixed32;
        final byte[] bytes;

        Field(int number, int wire, long varint, long fixed64, int fixed32, byte[] bytes) {
            this.number = number;
            this.wire = wire;
            this.varint = varint;
            this.fixed64 = fixed64;
            this.fixed32 = fixed32;
            this.bytes = bytes;
        }

        String asString() {
            return bytes != null ? new String(bytes, StandardCharsets.UTF_8) : "";
        }

        double asDouble() {
            return Double.longBitsToDouble(fixed64);
        }

        float asFloat() {
            return Float.intBitsToFloat(fixed32);
        }
    }

    private ProtoReader() {
    }

    static List<Field> parse(byte[] data) {
        return parse(data, 0, data != null ? data.length : 0);
    }

    static List<Field> parse(byte[] data, int off, int end) {
        List<Field> out = new ArrayList<>();
        if (data == null || off < 0 || end > data.length || off >= end) {
            return out;
        }
        int pos = off;
        while (pos < end) {
            long[] tagRes = readVarint(data, pos, end);
            if (tagRes == null) return null;
            long tag = tagRes[0];
            pos = (int) tagRes[1];
            int num = (int) (tag >>> 3);
            int wire = (int) (tag & 7L);
            if (num <= 0) return null;

            switch (wire) {
                case WIRE_VARINT: {
                    long[] v = readVarint(data, pos, end);
                    if (v == null) return null;
                    pos = (int) v[1];
                    out.add(new Field(num, wire, v[0], 0L, 0, null));
                    break;
                }
                case WIRE_I64: {
                    if (pos + 8 > end) return null;
                    long v = 0L;
                    for (int i = 0; i < 8; i++) v |= ((long) (data[pos + i] & 0xff)) << (8 * i);
                    pos += 8;
                    out.add(new Field(num, wire, 0L, v, 0, null));
                    break;
                }
                case WIRE_LEN: {
                    long[] lenRes = readVarint(data, pos, end);
                    if (lenRes == null) return null;
                    int len = (int) lenRes[0];
                    pos = (int) lenRes[1];
                    if (len < 0 || pos + len > end) return null;
                    byte[] copy = new byte[len];
                    System.arraycopy(data, pos, copy, 0, len);
                    pos += len;
                    out.add(new Field(num, wire, 0L, 0L, 0, copy));
                    break;
                }
                case WIRE_I32: {
                    if (pos + 4 > end) return null;
                    int v = 0;
                    for (int i = 0; i < 4; i++) v |= (data[pos + i] & 0xff) << (8 * i);
                    pos += 4;
                    out.add(new Field(num, wire, 0L, 0L, v, null));
                    break;
                }
                default:
                    return null;
            }
        }
        return out;
    }

    private static long[] readVarint(byte[] data, int pos, int end) {
        long res = 0L;
        int shift = 0;
        while (pos < end && shift < 64) {
            int b = data[pos++] & 0xff;
            res |= ((long) (b & 0x7f)) << shift;
            if ((b & 0x80) == 0) {
                return new long[]{res, pos};
            }
            shift += 7;
        }
        return null;
    }

    /** Formats a protobuf wire tree for compact log inspection (depth-limited). */
    static String dump(byte[] data, int maxDepth) {
        StringBuilder sb = new StringBuilder();
        dumpInto(data, 0, maxDepth, sb);
        return sb.toString();
    }

    private static void dumpInto(byte[] data, int depth, int maxDepth, StringBuilder sb) {
        List<Field> fields = parse(data);
        if (fields == null) {
            sb.append("<raw ").append(data != null ? data.length : 0).append("b>");
            return;
        }
        sb.append('{');
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) sb.append(", ");
            Field f = fields.get(i);
            sb.append(f.number).append(':');
            if (f.wire == WIRE_VARINT) {
                sb.append(f.varint);
            } else if (f.wire == WIRE_I64) {
                sb.append(String.format(Locale.ROOT, "d=%.6f/i64=%d", f.asDouble(), f.fixed64));
            } else if (f.wire == WIRE_I32) {
                sb.append(String.format(Locale.ROOT, "f=%.3f/i32=%d", f.asFloat(), f.fixed32));
            } else {
                byte[] b = f.bytes;
                if (looksPrintableUtf8(b)) {
                    sb.append('"').append(truncate(f.asString(), 80)).append('"');
                } else if (depth < maxDepth && b.length > 0 && parse(b) != null) {
                    dumpInto(b, depth + 1, maxDepth, sb);
                } else {
                    sb.append('<').append(b.length).append("b>");
                }
            }
        }
        sb.append('}');
    }

    private static boolean looksPrintableUtf8(byte[] b) {
        if (b.length == 0) return true;
        String s = new String(b, StandardCharsets.UTF_8);
        if (s.indexOf('\ufffd') >= 0) return false;
        int printable = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c != 0x7f) printable++;
            else if (c != '\n' && c != '\r' && c != '\t') return false;
        }
        return printable == s.length() || b.length > 2;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    static String toHex(byte[] b, int maxBytes) {
        if (b == null) return "";
        int n = Math.min(b.length, maxBytes);
        StringBuilder sb = new StringBuilder(n * 2 + 8);
        for (int i = 0; i < n; i++) {
            sb.append(String.format(Locale.ROOT, "%02x", b[i] & 0xff));
        }
        if (b.length > n) sb.append("...(").append(b.length).append("b)");
        return sb.toString();
    }
}
