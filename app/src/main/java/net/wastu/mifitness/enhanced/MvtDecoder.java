package net.wastu.mifitness.enhanced;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal zero-dependency Mapbox Vector Tile (MVT v2.1) decoder.
 * Parses only the 7 rendering layers (water, waterway, landcover, landuse, building,
 * transportation, transportation_name) and skips heavy layers like poi/housenumber in O(1).
 */
final class MvtDecoder {

    static final int LAYER_NONE = 0;
    static final int LAYER_WATER = 1;
    static final int LAYER_WATERWAY = 2;
    static final int LAYER_LANDCOVER = 3;
    static final int LAYER_LANDUSE = 4;
    static final int LAYER_BUILDING = 5;
    static final int LAYER_ROAD = 6;
    static final int LAYER_ROAD_NAME = 7;

    static final int GEOM_POINT = 1;
    static final int GEOM_LINE = 2;
    static final int GEOM_POLY = 3;

    // Road classes ranked lowest-to-highest for draw order and label priority.
    static final int ROAD_PATH = 1;
    static final int ROAD_SERVICE = 2;
    static final int ROAD_MINOR = 3;
    static final int ROAD_TERTIARY = 4;
    static final int ROAD_SECONDARY = 5;
    static final int ROAD_PRIMARY = 6;
    static final int ROAD_TRUNK = 7;
    static final int ROAD_MOTORWAY = 8;

    static final class Feature {
        final int geomType;
        final int kind;      // ROAD_* for roads/labels, else 0
        final String label;  // non-null only for transportation_name
        final int[] coords;  // flat [x0, y0, x1, y1, ...]
        final int[] parts;   // vertex count of each subpath/ring

        Feature(int geomType, int kind, String label, int[] coords, int[] parts) {
            this.geomType = geomType;
            this.kind = kind;
            this.label = label;
            this.coords = coords;
            this.parts = parts;
        }
    }

    static final class TileData {
        final int z;
        final int x;
        final int y;
        final int extent;
        final List<Feature> water = new ArrayList<>();
        final List<Feature> waterways = new ArrayList<>();
        final List<Feature> parks = new ArrayList<>();
        final List<Feature> landuse = new ArrayList<>();
        final List<Feature> buildings = new ArrayList<>();
        final List<Feature> roads = new ArrayList<>();
        final List<Feature> labels = new ArrayList<>();

        TileData(int z, int x, int y, int extent) {
            this.z = z;
            this.x = x;
            this.y = y;
            this.extent = extent > 0 ? extent : 4096;
        }
    }

    private MvtDecoder() {
    }

    // Synchronized: the varint cursor (nextPos) is static, and fetch + render threads both decode.
    static synchronized TileData decode(byte[] data, int z, int x, int y) {
        if (data == null || data.length == 0) return null;
        TileData tile = new TileData(z, x, y, 4096);
        int pos = 0;
        int end = data.length;
        int extent = 4096;
        while (pos < end) {
            int tag = readVarint32(data, pos, end);
            if (tag < 0) return null;
            pos = nextPos;
            int fn = tag >>> 3;
            int wt = tag & 7;
            if (wt == 2) {
                int len = readVarint32(data, pos, end);
                if (len < 0 || pos + nextDelta + len > end) return null;
                int subStart = nextPos;
                int subEnd = subStart + len;
                pos = subEnd;
                if (fn == 3) {
                    int ext = parseLayer(data, subStart, subEnd, tile);
                    if (ext > 0) extent = ext;
                }
            } else {
                pos = skipValue(data, pos, end, wt);
                if (pos < 0) return null;
            }
        }
        return extent == tile.extent ? tile : copyWithExtent(tile, extent);
    }

    private static TileData copyWithExtent(TileData src, int extent) {
        TileData out = new TileData(src.z, src.x, src.y, extent);
        out.water.addAll(src.water);
        out.waterways.addAll(src.waterways);
        out.parks.addAll(src.parks);
        out.landuse.addAll(src.landuse);
        out.buildings.addAll(src.buildings);
        out.roads.addAll(src.roads);
        out.labels.addAll(src.labels);
        return out;
    }

    private static int parseLayer(byte[] data, int start, int end, TileData tile) {
        // First pass: check layer name, extent, keys, string values, and feature ranges.
        int pos = start;
        int layerKind = -1;
        int extent = 4096;
        List<String> keys = new ArrayList<>();
        List<String> values = new ArrayList<>();
        List<int[]> featRanges = new ArrayList<>();
        while (pos < end) {
            int tag = readVarint32(data, pos, end);
            if (tag < 0) return extent;
            pos = nextPos;
            int fn = tag >>> 3;
            int wt = tag & 7;
            if (wt == 2) {
                int len = readVarint32(data, pos, end);
                if (len < 0 || nextPos + len > end) return extent;
                int s = nextPos;
                int e = s + len;
                pos = e;
                if (fn == 1) {
                    String name = new String(data, s, len, StandardCharsets.UTF_8);
                    layerKind = classifyLayer(name);
                    if (layerKind == LAYER_NONE) {
                        return extent;
                    }
                } else if (fn == 2) {
                    featRanges.add(new int[]{s, e});
                } else if (fn == 3) {
                    keys.add(new String(data, s, len, StandardCharsets.UTF_8));
                } else if (fn == 4) {
                    values.add(parseStringValue(data, s, e));
                }
            } else if (wt == 0) {
                int v = readVarint32(data, pos, end);
                if (v < 0) return extent;
                pos = nextPos;
                if (fn == 5 && v > 0) extent = v;
            } else {
                pos = skipValue(data, pos, end, wt);
                if (pos < 0) return extent;
            }
        }
        if (layerKind <= LAYER_NONE || featRanges.isEmpty()) return extent;

        int keyClass = keys.indexOf("class");
        int keyNameLatin = keys.indexOf("name:latin");
        int keyName = keys.indexOf("name");
        int keyNameInt = keys.indexOf("name_int");
        int keyNameEn = keys.indexOf("name:en");

        for (int[] range : featRanges) {
            parseFeature(data, range[0], range[1], layerKind, values,
                    keyClass, keyNameLatin, keyName, keyNameInt, keyNameEn, tile);
        }
        return extent;
    }

    private static int classifyLayer(String name) {
        switch (name) {
            case "water": return LAYER_WATER;
            case "waterway": return LAYER_WATERWAY;
            case "landcover": return LAYER_LANDCOVER;
            case "landuse": return LAYER_LANDUSE;
            case "building": return LAYER_BUILDING;
            case "transportation": return LAYER_ROAD;
            case "transportation_name": return LAYER_ROAD_NAME;
            default: return LAYER_NONE;
        }
    }

    private static void parseFeature(byte[] data, int start, int end, int layerKind,
                                     List<String> values, int keyClass,
                                     int keyNameLatin, int keyName, int keyNameInt, int keyNameEn,
                                     TileData tile) {
        int pos = start;
        int geomType = 0;
        int tagsStart = -1, tagsEnd = -1;
        int geomStart = -1, geomEnd = -1;
        while (pos < end) {
            int tag = readVarint32(data, pos, end);
            if (tag < 0) return;
            pos = nextPos;
            int fn = tag >>> 3;
            int wt = tag & 7;
            if (fn == 3 && wt == 0) {
                geomType = readVarint32(data, pos, end);
                if (geomType < 0) return;
                pos = nextPos;
            } else if (wt == 2) {
                int len = readVarint32(data, pos, end);
                if (len < 0 || nextPos + len > end) return;
                int s = nextPos;
                int e = s + len;
                pos = e;
                if (fn == 2) { tagsStart = s; tagsEnd = e; }
                else if (fn == 4) { geomStart = s; geomEnd = e; }
            } else {
                pos = skipValue(data, pos, end, wt);
                if (pos < 0) return;
            }
        }
        if (geomStart < 0 || geomEnd <= geomStart) return;

        String cls = null;
        String nameLatin = null, nameRaw = null, nameInt = null, nameEn = null;
        if (tagsStart >= 0 && tagsEnd > tagsStart) {
            int p = tagsStart;
            while (p < tagsEnd) {
                int k = readVarint32(data, p, tagsEnd);
                if (k < 0) break;
                p = nextPos;
                int v = readVarint32(data, p, tagsEnd);
                if (v < 0) break;
                p = nextPos;
                if (v < 0 || v >= values.size()) continue;
                String sv = values.get(v);
                if (sv == null) continue;
                if (k == keyClass) cls = sv;
                else if (k == keyNameLatin) nameLatin = sv;
                else if (k == keyName) nameRaw = sv;
                else if (k == keyNameInt) nameInt = sv;
                else if (k == keyNameEn) nameEn = sv;
            }
        }

        int kind = 0;
        String label = null;
        if (layerKind == LAYER_ROAD) {
            if (geomType != GEOM_LINE) return;
            kind = classifyRoad(cls);
            if (kind == 0) return;
        } else if (layerKind == LAYER_ROAD_NAME) {
            if (geomType != GEOM_LINE) return;
            if ("busway".equals(cls) || "bridge".equals(cls)) return;
            kind = classifyRoad(cls);
            if (kind < ROAD_MINOR) return;
            label = firstNonEmpty(nameLatin, nameRaw, nameEn, nameInt);
            if (label == null) return;
        } else if (layerKind == LAYER_LANDCOVER) {
            if (geomType != GEOM_POLY) return;
            if (!"grass".equals(cls) && !"wood".equals(cls) && !"park".equals(cls)) return;
        } else if (layerKind == LAYER_LANDUSE) {
            if (geomType != GEOM_POLY) return;
            if ("park".equals(cls) || "pitch".equals(cls) || "cemetery".equals(cls) || "stadium".equals(cls)) {
                layerKind = LAYER_LANDCOVER;
            } else if (!"school".equals(cls) && !"university".equals(cls) && !"hospital".equals(cls)
                    && !"commercial".equals(cls) && !"residential".equals(cls)) {
                return;
            }
        } else if (layerKind == LAYER_WATER) {
            if (geomType != GEOM_POLY) return;
        } else if (layerKind == LAYER_WATERWAY) {
            if (geomType != GEOM_LINE) return;
        } else if (layerKind == LAYER_BUILDING) {
            if (geomType != GEOM_POLY) return;
        }

        Feature feat = decodeGeometry(data, geomStart, geomEnd, geomType, kind, label);
        if (feat == null) return;
        switch (layerKind) {
            case LAYER_WATER: tile.water.add(feat); break;
            case LAYER_WATERWAY: tile.waterways.add(feat); break;
            case LAYER_LANDCOVER: tile.parks.add(feat); break;
            case LAYER_LANDUSE: tile.landuse.add(feat); break;
            case LAYER_BUILDING: tile.buildings.add(feat); break;
            case LAYER_ROAD: tile.roads.add(feat); break;
            case LAYER_ROAD_NAME: tile.labels.add(feat); break;
            default: break;
        }
    }

    private static int classifyRoad(String cls) {
        if (cls == null) return 0;
        if (cls.startsWith("motorway")) return ROAD_MOTORWAY;
        if (cls.startsWith("trunk")) return ROAD_TRUNK;
        if (cls.startsWith("primary")) return ROAD_PRIMARY;
        if (cls.startsWith("secondary")) return ROAD_SECONDARY;
        if (cls.startsWith("tertiary") || "bridge".equals(cls)) return ROAD_TERTIARY;
        if (cls.startsWith("minor")) return ROAD_MINOR;
        if ("service".equals(cls)) return ROAD_SERVICE;
        if ("path".equals(cls) || "track".equals(cls)) return ROAD_PATH;
        return 0;
    }

    private static Feature decodeGeometry(byte[] data, int start, int end,
                                          int geomType, int kind, String label) {
        int cap = Math.max(8, (end - start) / 2);
        int[] coords = new int[cap * 2];
        int ci = 0;
        int[] parts = new int[8];
        int pi = 0;
        int curPartCount = 0;
        int cx = 0, cy = 0;
        int pos = start;
        while (pos < end) {
            int cmdInt = readVarint32(data, pos, end);
            if (cmdInt < 0) break;
            pos = nextPos;
            int cmd = cmdInt & 0x7;
            int count = cmdInt >>> 3;
            if (cmd == 1) {
                for (int i = 0; i < count; i++) {
                    if (curPartCount > 0) {
                        parts = ensureIntCap(parts, pi + 1);
                        parts[pi++] = curPartCount;
                        curPartCount = 0;
                    }
                    int px = readVarint32(data, pos, end);
                    if (px < 0) break;
                    pos = nextPos;
                    int py = readVarint32(data, pos, end);
                    if (py < 0) break;
                    pos = nextPos;
                    cx += (px >>> 1) ^ -(px & 1);
                    cy += (py >>> 1) ^ -(py & 1);
                    coords = ensureIntCap(coords, ci + 2);
                    coords[ci++] = cx;
                    coords[ci++] = cy;
                    curPartCount = 1;
                }
            } else if (cmd == 2) {
                for (int i = 0; i < count; i++) {
                    int px = readVarint32(data, pos, end);
                    if (px < 0) break;
                    pos = nextPos;
                    int py = readVarint32(data, pos, end);
                    if (py < 0) break;
                    pos = nextPos;
                    cx += (px >>> 1) ^ -(px & 1);
                    cy += (py >>> 1) ^ -(py & 1);
                    coords = ensureIntCap(coords, ci + 2);
                    coords[ci++] = cx;
                    coords[ci++] = cy;
                    curPartCount++;
                }
            } else if (cmd == 7) {
                if (curPartCount > 0) {
                    parts = ensureIntCap(parts, pi + 1);
                    parts[pi++] = curPartCount;
                    curPartCount = 0;
                }
            } else {
                break;
            }
        }
        if (curPartCount > 0) {
            parts = ensureIntCap(parts, pi + 1);
            parts[pi++] = curPartCount;
        }
        if (ci == 0 || pi == 0) return null;
        int[] outCoords = new int[ci];
        System.arraycopy(coords, 0, outCoords, 0, ci);
        int[] outParts = new int[pi];
        System.arraycopy(parts, 0, outParts, 0, pi);
        return new Feature(geomType, kind, label, outCoords, outParts);
    }

    private static String parseStringValue(byte[] data, int start, int end) {
        int pos = start;
        while (pos < end) {
            int tag = readVarint32(data, pos, end);
            if (tag < 0) return null;
            pos = nextPos;
            int fn = tag >>> 3;
            int wt = tag & 7;
            if (wt == 2) {
                int len = readVarint32(data, pos, end);
                if (len < 0 || nextPos + len > end) return null;
                int s = nextPos;
                pos = s + len;
                if (fn == 1) return new String(data, s, len, StandardCharsets.UTF_8);
            } else {
                pos = skipValue(data, pos, end, wt);
                if (pos < 0) return null;
            }
        }
        return null;
    }

    private static String firstNonEmpty(String a, String b, String c, String d) {
        if (a != null && !a.trim().isEmpty()) return a.trim();
        if (b != null && !b.trim().isEmpty()) return b.trim();
        if (c != null && !c.trim().isEmpty()) return c.trim();
        if (d != null && !d.trim().isEmpty()) return d.trim();
        return null;
    }

    private static int[] ensureIntCap(int[] arr, int need) {
        if (arr.length >= need) return arr;
        int cap = Math.max(need, arr.length * 2);
        int[] next = new int[cap];
        System.arraycopy(arr, 0, next, 0, arr.length);
        return next;
    }

    private static int nextPos;
    private static int nextDelta;

    private static int readVarint32(byte[] data, int pos, int end) {
        int start = pos;
        int res = 0;
        int shift = 0;
        while (pos < end && shift < 35) {
            int b = data[pos++] & 0xff;
            res |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                nextPos = pos;
                nextDelta = pos - start;
                return res;
            }
            shift += 7;
        }
        return -1;
    }

    private static int skipValue(byte[] data, int pos, int end, int wt) {
        switch (wt) {
            case 0:
                while (pos < end) {
                    if ((data[pos++] & 0x80) == 0) return pos;
                }
                return -1;
            case 1:
                return pos + 8 <= end ? pos + 8 : -1;
            case 2: {
                int len = readVarint32(data, pos, end);
                return (len >= 0 && nextPos + len <= end) ? nextPos + len : -1;
            }
            case 5:
                return pos + 4 <= end ? pos + 4 : -1;
            default:
                return -1;
        }
    }
}
