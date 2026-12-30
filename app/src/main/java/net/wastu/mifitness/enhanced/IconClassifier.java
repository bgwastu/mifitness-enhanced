package net.wastu.mifitness.enhanced;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java maneuver classifier and turn-vibration deduplicator adapted from starpath's
 * IconClassifier (16x16 minority-polarity recentered mask) and NavDedup.
 *
 * Output cues match OpenMemeBand's vibration codes: l, r, u, s, a (or "" for unknown).
 */
final class IconClassifier {

    static final int GRID = 16;
    private static final int MIN_FG_PIXELS = 8;
    private static final int MIN_FG_CELLS = 6;
    private static final int MAX_FG_CELLS = GRID * GRID - 6;
    private static final int MIN_HEIGHT = 8;
    private static final int MAX_BOTTOM_WIDTH = 8;
    private static final int LOOP_MIN_HOLE = 4;
    private static final double LOOP_DELTA = 1.0;
    private static final double TURN_DELTA = 1.5;
    private static final double CENTER_TOL = 1.75;
    private static final int MAX_APEX_WIDTH = 2;

    enum Maneuver {
        LEFT("l"),
        RIGHT("r"),
        SLIGHT_LEFT("sl"),
        SLIGHT_RIGHT("sr"),
        SHARP_LEFT("hl"),
        SHARP_RIGHT("hr"),
        KEEP_LEFT("kl"),
        KEEP_RIGHT("kr"),
        ROUNDABOUT("rb"),
        UTURN("u"),
        STRAIGHT("s"),
        DESTINATION("a"),
        UNKNOWN("q");

        final String cueCode;

        Maneuver(String cueCode) {
            this.cueCode = cueCode;
        }
    }

    private static final Pattern ARRIVAL_DIST_RE = Pattern.compile(
            "^(?:arrived|you\\s+have\\s+arrived|tiba|sampai)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ARRIVAL_RE = Pattern.compile(
            "(?:^(?:your\\s+destination\\b|you\\s+have\\s+(?:arrived|reached)\\b|arriv(?:e|ed|ing)\\s+(?:at|on)\\b|tujuan\\s+anda\\b|anda\\s+telah\\s+(?:tiba|sampai)\\b)|\\b(?:destination\\s+(?:is|will\\s+be)|reach(?:ed)?\\s+(?:your\\s+)?destination)\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UTURN_RE = Pattern.compile(
            "(?:\\bu-?\\s?turn\\b|\\bputar\\s+balik\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROUNDABOUT_RE = Pattern.compile(
            "(?:\\broundabout\\b|\\btraffic\\s+circle\\b|\\bbundaran\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHARP_LEFT_RE = Pattern.compile(
            "(?:\\bsharp(?:ly)?\\s+(?:to\\s+the\\s+)?left\\b|\\bbelok\\s+tajam\\s+(?:ke\\s+)?kiri\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHARP_RIGHT_RE = Pattern.compile(
            "(?:\\bsharp(?:ly)?\\s+(?:to\\s+the\\s+)?right\\b|\\bbelok\\s+tajam\\s+(?:ke\\s+)?kanan\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SLIGHT_LEFT_RE = Pattern.compile(
            "(?:\\b(?:slight(?:ly)?|bear)\\s+(?:to\\s+the\\s+)?left\\b|\\bserong\\s+kiri\\b|\\bbelok\\s+sedikit\\s+(?:ke\\s+)?kiri\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SLIGHT_RIGHT_RE = Pattern.compile(
            "(?:\\b(?:slight(?:ly)?|bear)\\s+(?:to\\s+the\\s+)?right\\b|\\bserong\\s+kanan\\b|\\bbelok\\s+sedikit\\s+(?:ke\\s+)?kanan\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern KEEP_LEFT_RE = Pattern.compile(
            "(?:\\b(?:keep|stay)\\s+(?:to\\s+the\\s+)?left\\b|\\b(?:tetap|ambil)\\s+(?:di\\s+)?kiri\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern KEEP_RIGHT_RE = Pattern.compile(
            "(?:\\b(?:keep|stay)\\s+(?:to\\s+the\\s+)?right\\b|\\b(?:tetap|ambil)\\s+(?:di\\s+)?kanan\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEFT_RE = Pattern.compile(
            "(?:\\b(?:turn|exit)\\s+(?:to\\s+the\\s+)?left\\b|\\b(?:belok|keluar)\\s+(?:ke\\s+)?kiri\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RIGHT_RE = Pattern.compile(
            "(?:\\b(?:turn|exit)\\s+(?:to\\s+the\\s+)?right\\b|\\b(?:belok|keluar)\\s+(?:ke\\s+)?kanan\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRAIGHT_RE = Pattern.compile(
            "(?:\\b(?:continue|go|head|keep|stay)\\s+(?:straight|on|along|toward|towards)\\b|\\bstraight\\s+ahead\\b|^head\\s+(?:north|south|east|west|northeast|northwest|southeast|southwest|utara|selatan|timur|barat)\\b|\\b(?:follow|lanjut|terus|lurus)\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ROAD_SUFFIX_RE = Pattern.compile(
            "\\s+(?:onto|into|toward|towards|ke|menuju)\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern DIST_RE = Pattern.compile(
            "^\\s*(\\d+(?:[.,]\\d+)?)\\s*(m|km|ft|yd|yds|mi)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern THOUSANDS_RE = Pattern.compile("[.,](?=\\d{3}$)");

    private IconClassifier() {
    }

    static boolean isArrivalText(String s) {
        if (s == null || s.isEmpty()) return false;
        String norm = s.replace('\u00a0', ' ').trim();
        return ARRIVAL_DIST_RE.matcher(norm).find() || ARRIVAL_RE.matcher(norm).find();
    }

    static boolean hasTextCue(String instruction) {
        return classifyText(instruction) != Maneuver.UNKNOWN;
    }

    private static Maneuver classifyText(String instruction) {
        String norm = instruction != null ? instruction.replace('\u00a0', ' ').trim() : "";
        if (norm.isEmpty()) return Maneuver.UNKNOWN;
        if (ARRIVAL_RE.matcher(norm).find()) return Maneuver.DESTINATION;
        String action = ROAD_SUFFIX_RE.split(norm, 2)[0];
        if (action.isEmpty()) return Maneuver.UNKNOWN;
        if (UTURN_RE.matcher(action).find()) return Maneuver.UTURN;
        // Check explicit directions before ROUNDABOUT_RE so "At the roundabout, turn right" yields RIGHT.
        if (SHARP_LEFT_RE.matcher(action).find()) return Maneuver.SHARP_LEFT;
        if (SHARP_RIGHT_RE.matcher(action).find()) return Maneuver.SHARP_RIGHT;
        if (SLIGHT_LEFT_RE.matcher(action).find()) return Maneuver.SLIGHT_LEFT;
        if (SLIGHT_RIGHT_RE.matcher(action).find()) return Maneuver.SLIGHT_RIGHT;
        if (KEEP_LEFT_RE.matcher(action).find()) return Maneuver.KEEP_LEFT;
        if (KEEP_RIGHT_RE.matcher(action).find()) return Maneuver.KEEP_RIGHT;
        boolean left = LEFT_RE.matcher(action).find();
        boolean right = RIGHT_RE.matcher(action).find();
        if (left && !right) return Maneuver.LEFT;
        if (right && !left) return Maneuver.RIGHT;
        if (ROUNDABOUT_RE.matcher(action).find()) return Maneuver.ROUNDABOUT;
        if (STRAIGHT_RE.matcher(action).find()) return Maneuver.STRAIGHT;
        return Maneuver.UNKNOWN;
    }

    /**
     * Classifies a step using text rules first, then icon geometry.
     * Suppresses DESTINATION icons when remaining trip meters exceed 500 m (roundabout loop guard).
     */
    static Maneuver classify(String instruction, int[] pixels, int w, int h, int remainingMeters) {
        Maneuver fromText = classifyText(instruction);
        if (fromText != Maneuver.UNKNOWN) {
            return fromText;
        }
        if (pixels != null && w > 0 && h > 0) {
            Maneuver fromIcon = classifyPixels(pixels, w, h);
            if (fromIcon == Maneuver.DESTINATION && remainingMeters > 500) {
                fromIcon = Maneuver.UNKNOWN;
            }
            if (fromIcon != Maneuver.UNKNOWN) {
                return fromIcon;
            }
        }
        return Maneuver.UNKNOWN;
    }

    static Maneuver classifyPixels(int[] pixels, int width, int height) {
        boolean[] mask = toMask(pixels, width, height);
        if (mask == null) {
            return Maneuver.UNKNOWN;
        }
        return directionFromMask(recenter(mask));
    }

    static boolean[] toMask(int[] pixels, int width, int height) {
        int n = width * height;
        if (pixels.length < n || width < 4 || height < 4) {
            return null;
        }
        double[] lum = new double[n];
        int bright = 0;
        int dark = 0;
        for (int i = 0; i < n; i++) {
            int c = pixels[i];
            int a = (c >>> 24) & 0xff;
            if (a < 32) {
                lum[i] = -1.0;
                continue;
            }
            int r = (c >>> 16) & 0xff;
            int g = (c >>> 8) & 0xff;
            int b = c & 0xff;
            double l = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
            lum[i] = l;
            if (l > 0.70) bright++;
            else if (l < 0.35) dark++;
        }
        if (bright == 0 && dark == 0) {
            return null;
        }
        boolean fgIsBright = (bright <= dark || dark == 0);
        int fgCount = fgIsBright ? bright : dark;
        if (fgCount < MIN_FG_PIXELS) {
            return null;
        }
        boolean[] mask = new boolean[GRID * GRID];
        float cellW = width / (float) GRID;
        float cellH = height / (float) GRID;
        int fgCells = 0;
        for (int gy = 0; gy < GRID; gy++) {
            int y0 = (int) (gy * cellH);
            int y1 = Math.min(height, Math.max(y0 + 1, (int) ((gy + 1) * cellH)));
            for (int gx = 0; gx < GRID; gx++) {
                int x0 = (int) (gx * cellW);
                int x1 = Math.min(width, Math.max(x0 + 1, (int) ((gx + 1) * cellW)));
                int total = 0;
                int fg = 0;
                for (int y = y0; y < y1; y++) {
                    int row = y * width;
                    for (int x = x0; x < x1; x++) {
                        double l = lum[row + x];
                        if (l < 0.0) continue;
                        total++;
                        if (fgIsBright ? l > 0.70 : l < 0.35) fg++;
                    }
                }
                if (total > 0 && fg * 4 >= total) {
                    mask[gy * GRID + gx] = true;
                    fgCells++;
                }
            }
        }
        if (fgCells < MIN_FG_CELLS || fgCells > MAX_FG_CELLS) {
            return null;
        }
        return mask;
    }

    static boolean[] recenter(boolean[] mask) {
        int minX = GRID, maxX = -1, minY = GRID, maxY = -1;
        for (int y = 0; y < GRID; y++) {
            for (int x = 0; x < GRID; x++) {
                if (mask[y * GRID + x]) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0) return mask;
        int dx = (GRID - (maxX - minX + 1)) / 2 - minX;
        int dy = (GRID - (maxY - minY + 1)) / 2 - minY;
        boolean[] out = new boolean[GRID * GRID];
        for (int y = 0; y < GRID; y++) {
            for (int x = 0; x < GRID; x++) {
                if (mask[y * GRID + x]) {
                    int nx = x + dx;
                    int ny = y + dy;
                    if (nx >= 0 && nx < GRID && ny >= 0 && ny < GRID) {
                        out[ny * GRID + nx] = true;
                    }
                }
            }
        }
        return out;
    }

    static Maneuver directionFromMask(boolean[] mask) {
        int minY = GRID, maxY = -1;
        double topSumX = 0, botSumX = 0, allSumX = 0;
        int topCnt = 0, botCnt = 0, allCnt = 0;
        for (int y = 0; y < GRID; y++) {
            for (int x = 0; x < GRID; x++) {
                if (!mask[y * GRID + x]) continue;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                allSumX += x;
                allCnt++;
                if (y < GRID / 2) {
                    topSumX += x;
                    topCnt++;
                } else {
                    botSumX += x;
                    botCnt++;
                }
            }
        }
        if (allCnt == 0 || (maxY - minY + 1) < MIN_HEIGHT || topCnt == 0 || botCnt == 0) {
            return Maneuver.UNKNOWN;
        }
        int edgeWidth = 0;
        for (int y = maxY; y >= Math.max(GRID / 2, maxY - 1); y--) {
            int rowMin = GRID, rowMax = -1;
            for (int x = 0; x < GRID; x++) {
                if (mask[y * GRID + x]) {
                    if (x < rowMin) rowMin = x;
                    if (x > rowMax) rowMax = x;
                }
            }
            if (rowMax >= rowMin) {
                edgeWidth = Math.max(edgeWidth, rowMax - rowMin + 1);
            }
        }
        if (edgeWidth > MAX_BOTTOM_WIDTH) {
            return Maneuver.DESTINATION;
        }
        // Loop/roundabout icons can invert centroid delta in left-hand traffic; defer to text or macro polyline angle.
        if (maxEnclosedHole(mask) >= LOOP_MIN_HOLE) {
            return Maneuver.UNKNOWN;
        }
        double delta = (topSumX / topCnt) - (botSumX / botCnt);
        if (delta <= -TURN_DELTA) return Maneuver.LEFT;
        if (delta >= TURN_DELTA) return Maneuver.RIGHT;

        double meanX = allSumX / allCnt;
        int apexMin = GRID, apexMax = -1;
        for (int x = 0; x < GRID; x++) {
            if (mask[minY * GRID + x]) {
                if (x < apexMin) apexMin = x;
                if (x > apexMax) apexMax = x;
            }
        }
        int apexWidth = apexMax >= apexMin ? (apexMax - apexMin + 1) : GRID;
        if (Math.abs(meanX - 7.5) <= CENTER_TOL && apexWidth <= MAX_APEX_WIDTH) {
            return Maneuver.STRAIGHT;
        }
        return Maneuver.UNKNOWN;
    }

    private static int maxEnclosedHole(boolean[] mask) {
        int pad = GRID + 2;
        boolean[] visited = new boolean[pad * pad];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        visited[0] = true;
        q.add(0);
        int[] dirs = {1, 0, -1, 0, 0, 1, 0, -1};
        while (!q.isEmpty()) {
            int cur = q.poll();
            int px = cur % pad;
            int py = cur / pad;
            for (int d = 0; d < 8; d += 2) {
                int nx = px + dirs[d];
                int ny = py + dirs[d + 1];
                if (nx < 0 || nx >= pad || ny < 0 || ny >= pad) continue;
                int idx = ny * pad + nx;
                if (visited[idx]) continue;
                int gx = nx - 1;
                int gy = ny - 1;
                if (gx >= 0 && gx < GRID && gy >= 0 && gy < GRID && mask[gy * GRID + gx]) continue;
                visited[idx] = true;
                q.add(idx);
            }
        }
        boolean[] seenHole = new boolean[GRID * GRID];
        int best = 0;
        for (int y = 0; y < GRID; y++) {
            for (int x = 0; x < GRID; x++) {
                int gi = y * GRID + x;
                if (mask[gi] || seenHole[gi] || visited[(y + 1) * pad + (x + 1)]) continue;
                int count = 0;
                ArrayDeque<Integer> hq = new ArrayDeque<>();
                seenHole[gi] = true;
                hq.add(gi);
                while (!hq.isEmpty()) {
                    int h = hq.poll();
                    count++;
                    int hx = h % GRID;
                    int hy = h / GRID;
                    for (int d = 0; d < 8; d += 2) {
                        int nx = hx + dirs[d];
                        int ny = hy + dirs[d + 1];
                        if (nx < 0 || nx >= GRID || ny < 0 || ny >= GRID) continue;
                        int ni = ny * GRID + nx;
                        if (mask[ni] || seenHole[ni] || visited[(ny + 1) * pad + (nx + 1)]) continue;
                        seenHole[ni] = true;
                        hq.add(ni);
                    }
                }
                if (count > best) best = count;
            }
        }
        return best;
    }

    static boolean isCloseDistance(String distance, int closeMeters) {
        if (distance == null || distance.isEmpty()) return false;
        Matcher m = DIST_RE.matcher(distance.replace('\u00a0', ' ').replace('\u202f', ' ').trim());
        if (!m.find()) return false;
        String unit = m.group(2).toLowerCase(Locale.ROOT);
        String num = "km".equals(unit) ? m.group(1) : THOUSANDS_RE.matcher(m.group(1)).replaceAll("");
        double val;
        try {
            val = Double.parseDouble(num.replace(',', '.'));
        } catch (NumberFormatException e) {
            return false;
        }
        if (val < 0) return false;
        switch (unit) {
            case "m": return val <= closeMeters;
            case "ft": return val <= closeMeters * 3.28084;
            case "yd":
            case "yds": return val <= closeMeters * 1.09361;
            case "km": return val <= closeMeters / 1000.0;
            case "mi": return val <= closeMeters / 1609.344;
            default: return false;
        }
    }

    /** Normalized deduplication key ignoring distance countdowns and ETA strings. */
    static String dedupKey(Maneuver maneuver, String instruction) {
        String norm = instruction == null ? "" : instruction.toLowerCase(Locale.ROOT)
                .replace('\u00a0', ' ')
                .replace('\u202f', ' ')
                .replaceAll("\\s+", " ")
                .trim();
        return maneuver.name() + "|" + norm;
    }

    static final java.util.List<Integer> OFF_ROUTE_PATTERN = Arrays.asList(550);
    private static final java.util.List<Integer> TURN_ALERT = Arrays.asList(450);
    private static final java.util.List<Integer> ARRIVAL_ALERT = Arrays.asList(600);

    /** Single solid wrist alert (no multi-pulse patterns); straight is silent. */
    static java.util.List<Integer> patternFor(Maneuver m) {
        switch (m) {
            case LEFT:
            case SLIGHT_LEFT:
            case SHARP_LEFT:
            case KEEP_LEFT:
            case RIGHT:
            case SLIGHT_RIGHT:
            case SHARP_RIGHT:
            case KEEP_RIGHT:
            case UTURN:
            case ROUNDABOUT:
                return TURN_ALERT;
            case DESTINATION:
                return ARRIVAL_ALERT;
            case STRAIGHT:
            default:
                return java.util.Collections.emptyList();
        }
    }
}
