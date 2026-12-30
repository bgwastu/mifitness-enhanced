package net.wastu.mifitness.map;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extracts destination coordinates from Google Maps share text, geo: URIs, or raw "lat,lng". */
final class ShareLinkParser {

    private static final Pattern AT_COORDS = Pattern.compile("@(-?\\d{1,2}\\.\\d{3,}),(-?\\d{1,3}\\.\\d{3,})");
    private static final Pattern Q_COORDS = Pattern.compile("[?&](?:q|query|destination|ll|daddr)=(-?\\d{1,2}\\.\\d{3,})(?:,|%2C)(-?\\d{1,3}\\.\\d{3,})", Pattern.CASE_INSENSITIVE);
    private static final Pattern GEO_COORDS = Pattern.compile("geo:(-?\\d{1,2}\\.\\d+),(-?\\d{1,3}\\.\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_COORDS = Pattern.compile("(-?\\d{1,2}\\.\\d{3,})\\s*,\\s*(-?\\d{1,3}\\.\\d{3,})");

    private ShareLinkParser() {
    }

    static double[] parse(String input) {
        if (input == null || input.isEmpty()) return null;
        for (Pattern p : new Pattern[]{GEO_COORDS, Q_COORDS, AT_COORDS, RAW_COORDS}) {
            Matcher m = p.matcher(input);
            if (m.find()) {
                try {
                    double lat = Double.parseDouble(m.group(1));
                    double lng = Double.parseDouble(m.group(2));
                    if (lat >= -90.0 && lat <= 90.0 && lng >= -180.0 && lng <= 180.0) {
                        return new double[]{lat, lng};
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return null;
    }
}
