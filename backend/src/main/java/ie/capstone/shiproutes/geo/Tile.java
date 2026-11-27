package ie.capstone.shiproutes.geo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A lon/lat square used to query GFW presence. Positions inside it are only known to its size,
 * so a daily position is placed at its centre. Sizes halve on refinement: 10°, 5°, 2.5°, 1.25°.
 *
 * <p>The grid starts at longitude -180 and latitude -85 (10° bands -85..-75 ... 75..85), the grid
 * used for the Ever Given test in {@code data.py}. The polar caps beyond ±85° are left out.
 */
public record Tile(double west, double south, double size) {

    public static final double LAT0 = -85;
    public static final double LAT1 = 85;

    public Tile {
        if (size <= 0) {
            throw new IllegalArgumentException("size must be positive");
        }
    }

    /** The tile of the given size that contains a position (grid anchored at -180, -90). */
    public static Tile containing(double lon, double lat, double size) {
        double l = normaliseLon(lon);
        double w = Math.floor((l + 180.0) / size) * size - 180.0;
        double s = Math.floor((lat - LAT0) / size) * size + LAT0;
        s = Math.max(LAT0, Math.min(LAT1 - size, s));
        return new Tile(w, s, size);
    }

    /** Parses "west,south,east,north", as used in {@code data.py}. */
    public static Tile parse(String key) {
        String[] p = key.split(",");
        double w = Double.parseDouble(p[0]);
        double s = Double.parseDouble(p[1]);
        double e = Double.parseDouble(p[2]);
        return new Tile(w, s, e - w);
    }

    public double east() {
        return west + size;
    }

    public double north() {
        return south + size;
    }

    public double centreLon() {
        return west + size / 2;
    }

    public double centreLat() {
        return south + size / 2;
    }

    public boolean contains(double lon, double lat) {
        double l = normaliseLon(lon);
        return l >= west && l < east() && lat >= south && lat < north();
    }

    /** "west,south,east,north" with whole numbers where possible, e.g. "-10,35,0,45". */
    public String key() {
        return fmt(west) + "," + fmt(south) + "," + fmt(east()) + "," + fmt(north());
    }

    /** The 10° tile this one sits in. */
    public Tile parent10() {
        return containing(centreLon(), centreLat(), 10);
    }

    /** The four half-size tiles, south-west first. */
    public List<Tile> quarters() {
        double h = size / 2;
        return List.of(
                new Tile(west, south, h),
                new Tile(west + h, south, h),
                new Tile(west, south + h, h),
                new Tile(west + h, south + h, h));
    }

    /**
     * Tiles exactly {@code ring} steps away (8 for ring 1, 16 for ring 2), wrapping across the
     * antimeridian and dropping rows beyond the poles.
     */
    public List<Tile> ring(int ring) {
        List<Tile> out = new ArrayList<>();
        int cols = (int) Math.round(360.0 / size);
        for (int dy = -ring; dy <= ring; dy++) {
            for (int dx = -ring; dx <= ring; dx++) {
                if (Math.max(Math.abs(dx), Math.abs(dy)) != ring) {
                    continue;
                }
                if (Math.abs(dx) >= cols) {
                    continue;
                }
                double s = south + dy * size;
                if (s < LAT0 - 1e-9 || s + size > LAT1 + 1e-9) {
                    continue;
                }
                out.add(containing(west + dx * size + size / 2, s + size / 2, size));
            }
        }
        return out;
    }

    /** GeoJSON polygon, closed ring, counter-clockwise. */
    public String geoJson() {
        String w = fmt(west), s = fmt(south), e = fmt(east()), n = fmt(north());
        return "{\"type\":\"Polygon\",\"coordinates\":[[[" + w + "," + s + "],[" + e + "," + s + "],["
                + e + "," + n + "],[" + w + "," + n + "],[" + w + "," + s + "]]]}";
    }

    /** Longitude difference b - a, wrapped to [-180, 180). */
    public static double deltaLon(double a, double b) {
        double d = (b - a) % 360.0;
        if (d >= 180) {
            d -= 360;
        } else if (d < -180) {
            d += 360;
        }
        return d;
    }

    public static double normaliseLon(double lon) {
        double l = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return l == 180.0 ? -180.0 : l;
    }

    private static String fmt(double v) {
        if (v == Math.rint(v)) {
            return Long.toString((long) v);
        }
        String s = String.format(Locale.ROOT, "%.4f", v);
        return s.replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    @Override
    public String toString() {
        return key();
    }
}
