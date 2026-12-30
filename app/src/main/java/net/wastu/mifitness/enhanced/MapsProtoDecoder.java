package net.wastu.mifitness.enhanced;

import java.util.ArrayList;
import java.util.List;

/**
 * Decodes Google Maps 26.50.01 Wear OS Data Layer payloads verified on-device:
 * - /navigation_route: field 1 sessionId, field 2.1 dest (2=name, 3=addr, 4=lat/lng),
 *   field 2.3 polyline (1=origin lat/lng, 2=repeated cumulative float dLat/dLng deltas)
 * - /navigation_guidance: field 1 sessionId, field 2.1 loc (1=lat/lng, 2=bearing, 3=ts, 4=spd),
 *   2.6 distText, 2.8 etaText, 2.9 instruction, 2.12 52x52 RGBA PNG icon,
 *   2.17 turnMeters, 2.18 remSeconds, 2.19 remMeters
 *
 * Intentionally ignores field 4 (user account metadata).
 */
final class MapsProtoDecoder {

    private static final double CORRIDOR_RADIUS_M = 6_000.0;
    private static final int MAX_CORRIDOR_POINTS = 1_600;

    static final class RouteData {
        final long sessionId;
        final String destName;
        final double destLat;
        final double destLng;
        final double[] fullLatLng; // full lossless polyline [lat0, lng0, ...]

        RouteData(long sessionId, String destName, double destLat, double destLng, double[] fullLatLng) {
            this.sessionId = sessionId;
            this.destName = destName;
            this.destLat = destLat;
            this.destLng = destLng;
            this.fullLatLng = fullLatLng;
        }
    }

    static final class GuidanceData {
        final long sessionId;
        final boolean hasLocation;
        final double lat;
        final double lng;
        final double bearing;
        final double speed;
        final String distText;
        final String etaText;
        final String instruction;
        final byte[] iconPng;
        final int turnMeters;
        final int remSeconds;
        final int remMeters;

        GuidanceData(long sessionId, boolean hasLocation, double lat, double lng,
                     double bearing, double speed, String distText, String etaText,
                     String instruction, byte[] iconPng, int turnMeters, int remSeconds, int remMeters) {
            this.sessionId = sessionId;
            this.hasLocation = hasLocation;
            this.lat = lat;
            this.lng = lng;
            this.bearing = bearing;
            this.speed = speed;
            this.distText = distText;
            this.etaText = etaText;
            this.instruction = instruction;
            this.iconPng = iconPng;
            this.turnMeters = turnMeters;
            this.remSeconds = remSeconds;
            this.remMeters = remMeters;
        }
    }

    private MapsProtoDecoder() {
    }

    static RouteData decodeRoute(byte[] data) {
        List<ProtoReader.Field> root = ProtoReader.parse(data);
        if (root == null) return null;
        long sessionId = 0L;
        String destName = "";
        double destLat = 0.0;
        double destLng = 0.0;
        List<double[]> pts = new ArrayList<>();

        for (ProtoReader.Field f : root) {
            if (f.number == 1 && f.wire == ProtoReader.WIRE_VARINT) {
                sessionId = f.varint;
            } else if (f.number == 2 && f.wire == ProtoReader.WIRE_LEN) {
                List<ProtoReader.Field> body = ProtoReader.parse(f.bytes);
                if (body == null) continue;
                for (ProtoReader.Field b : body) {
                    if (b.number == 1 && b.wire == ProtoReader.WIRE_LEN) {
                        List<ProtoReader.Field> dest = ProtoReader.parse(b.bytes);
                        if (dest == null) continue;
                        for (ProtoReader.Field df : dest) {
                            if (df.number == 2 && df.wire == ProtoReader.WIRE_LEN) {
                                destName = df.asString().trim();
                            } else if (df.number == 4 && df.wire == ProtoReader.WIRE_LEN) {
                                double[] ll = readLatLng(df.bytes);
                                if (ll != null) {
                                    destLat = ll[0];
                                    destLng = ll[1];
                                }
                            }
                        }
                    } else if (b.number == 3 && b.wire == ProtoReader.WIRE_LEN) {
                        decodePolyline(b.bytes, pts);
                    }
                }
            }
        }
        if (pts.isEmpty() && destLat == 0.0 && destLng == 0.0) {
            return null;
        }
        double[] full = new double[pts.size() * 2];
        for (int i = 0; i < pts.size(); i++) {
            full[i * 2] = pts.get(i)[0];
            full[i * 2 + 1] = pts.get(i)[1];
        }
        return new RouteData(sessionId, destName, destLat, destLng, full);
    }

    /**
     * Extracts a full-resolution local corridor around (centerLat, centerLng) so every street turn
     * and curve renders pixel-accurately even on 130+ km trips without hitting Intent binder caps.
     */
    static double[] sliceCorridor(double[] full, double centerLat, double centerLng, boolean hasCenter) {
        int count = full != null ? full.length / 2 : 0;
        if (count == 0) return new double[0];
        if (count <= MAX_CORRIDOR_POINTS && !hasCenter) return full;

        int startIdx = 0;
        if (hasCenter) {
            double best = Double.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                double d = AnchorMath.distanceMeters(centerLat, centerLng, full[i * 2], full[i * 2 + 1]);
                if (d < best) {
                    best = d;
                    startIdx = i;
                }
            }
        }

        // Keep a short tail behind current position (~200 m) + full detail for next 6 km.
        int from = startIdx;
        double back = 0.0;
        while (from > 0 && back < 250.0) {
            back += AnchorMath.distanceMeters(
                    full[from * 2], full[from * 2 + 1], full[(from - 1) * 2], full[(from - 1) * 2 + 1]);
            from--;
        }

        int to = startIdx;
        double fwd = 0.0;
        while (to < count - 1 && fwd < CORRIDOR_RADIUS_M && (to - from + 1) < MAX_CORRIDOR_POINTS - 1) {
            fwd += AnchorMath.distanceMeters(
                    full[to * 2], full[to * 2 + 1], full[(to + 1) * 2], full[(to + 1) * 2 + 1]);
            to++;
        }

        int len = to - from + 1;
        boolean appendDest = to < count - 1;
        double[] out = new double[(len + (appendDest ? 1 : 0)) * 2];
        System.arraycopy(full, from * 2, out, 0, len * 2);
        if (appendDest) {
            // Keep final destination vertex outside viewport so pin never falsely triggers early.
            out[len * 2] = full[(count - 1) * 2];
            out[len * 2 + 1] = full[(count - 1) * 2 + 1];
        }
        return out;
    }

    private static void decodePolyline(byte[] polyBytes, List<double[]> out) {
        List<ProtoReader.Field> pf = ProtoReader.parse(polyBytes);
        if (pf == null) return;
        double curLat = 0.0;
        double curLng = 0.0;
        boolean hasOrigin = false;
        for (ProtoReader.Field f : pf) {
            if (f.number == 1 && f.wire == ProtoReader.WIRE_LEN) {
                double[] ll = readLatLng(f.bytes);
                if (ll != null) {
                    curLat = ll[0];
                    curLng = ll[1];
                    hasOrigin = true;
                    out.add(new double[]{curLat, curLng});
                }
            } else if (hasOrigin && f.number == 2 && f.wire == ProtoReader.WIRE_LEN) {
                List<ProtoReader.Field> df = ProtoReader.parse(f.bytes);
                if (df == null) continue;
                float dLat = 0f;
                float dLng = 0f;
                for (ProtoReader.Field d : df) {
                    if (d.number == 1 && d.wire == ProtoReader.WIRE_I32) dLat = d.asFloat();
                    else if (d.number == 2 && d.wire == ProtoReader.WIRE_I32) dLng = d.asFloat();
                }
                curLat += dLat;
                curLng += dLng;
                out.add(new double[]{curLat, curLng});
            }
        }
    }

    static GuidanceData decodeGuidance(byte[] data) {
        List<ProtoReader.Field> root = ProtoReader.parse(data);
        if (root == null) return null;
        long sessionId = 0L;
        boolean hasLoc = false;
        double lat = 0.0, lng = 0.0, bearing = 0.0, speed = 0.0;
        String distText = "", etaText = "", instruction = "";
        byte[] iconPng = null;
        int turnMeters = -1, remSeconds = -1, remMeters = -1;

        for (ProtoReader.Field f : root) {
            if (f.number == 1 && f.wire == ProtoReader.WIRE_VARINT) {
                sessionId = f.varint;
            } else if (f.number == 2 && f.wire == ProtoReader.WIRE_LEN) {
                List<ProtoReader.Field> body = ProtoReader.parse(f.bytes);
                if (body == null) continue;
                for (ProtoReader.Field b : body) {
                    switch (b.number) {
                        case 1:
                            if (b.wire == ProtoReader.WIRE_LEN) {
                                List<ProtoReader.Field> lf = ProtoReader.parse(b.bytes);
                                if (lf != null) {
                                    for (ProtoReader.Field l : lf) {
                                        if (l.number == 1 && l.wire == ProtoReader.WIRE_LEN) {
                                            double[] ll = readLatLng(l.bytes);
                                            if (ll != null) {
                                                lat = ll[0];
                                                lng = ll[1];
                                                hasLoc = true;
                                            }
                                        } else if (l.number == 2 && l.wire == ProtoReader.WIRE_I64) {
                                            bearing = l.asDouble();
                                        } else if (l.number == 4 && l.wire == ProtoReader.WIRE_I32) {
                                            speed = Math.max(0.0, l.asFloat());
                                        }
                                    }
                                }
                            }
                            break;
                        case 6:
                            if (b.wire == ProtoReader.WIRE_LEN) distText = b.asString().replace('\u00a0', ' ').trim();
                            break;
                        case 8:
                            if (b.wire == ProtoReader.WIRE_LEN) etaText = b.asString().replace('\u00a0', ' ').trim();
                            break;
                        case 9:
                            if (b.wire == ProtoReader.WIRE_LEN) instruction = b.asString().replace('\u00a0', ' ').trim();
                            break;
                        case 12:
                            if (b.wire == ProtoReader.WIRE_LEN && b.bytes.length >= 8) iconPng = b.bytes;
                            break;
                        case 17:
                            if (b.wire == ProtoReader.WIRE_VARINT) turnMeters = (int) b.varint;
                            break;
                        case 18:
                            if (b.wire == ProtoReader.WIRE_VARINT) remSeconds = (int) b.varint;
                            break;
                        case 19:
                            if (b.wire == ProtoReader.WIRE_VARINT) remMeters = (int) b.varint;
                            break;
                        default:
                            break;
                    }
                }
            }
        }
        return new GuidanceData(sessionId, hasLoc, lat, lng, bearing, speed,
                distText, etaText, instruction, iconPng, turnMeters, remSeconds, remMeters);
    }

    private static double[] readLatLng(byte[] b) {
        List<ProtoReader.Field> lf = ProtoReader.parse(b);
        if (lf == null) return null;
        double lat = 0.0, lng = 0.0;
        boolean hasLat = false, hasLng = false;
        for (ProtoReader.Field f : lf) {
            if (f.number == 1 && f.wire == ProtoReader.WIRE_I64) {
                lat = f.asDouble();
                hasLat = true;
            } else if (f.number == 2 && f.wire == ProtoReader.WIRE_I64) {
                lng = f.asDouble();
                hasLng = true;
            }
        }
        return (hasLat && hasLng) ? new double[]{lat, lng} : null;
    }
}
