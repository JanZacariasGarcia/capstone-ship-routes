package ie.capstone.shiproutes.route;

import java.time.Instant;
import java.time.LocalDate;

/**
 * One vessel-day inside one tile, from the GFW presence report (DAILY, grouped by vessel,
 * spatially aggregated). {@code entry}/{@code exit} are when the vessel entered and left the
 * tile on that visit, to the hour.
 */
public record PresenceRow(
        String vesselId,
        LocalDate date,
        double hours,
        double speedKn,
        Instant entry,
        Instant exit) {

    /** Tab-separated line used in the cache. */
    String toLine() {
        return vesselId + '\t' + date + '\t' + num(hours) + '\t' + num(speedKn) + '\t'
                + (entry == null ? "" : entry.toString()) + '\t' + (exit == null ? "" : exit.toString());
    }

    static PresenceRow fromLine(String line) {
        String[] p = line.split("\t", -1);
        return new PresenceRow(
                p[0],
                LocalDate.parse(p[1]),
                Double.parseDouble(p[2]),
                Double.parseDouble(p[3]),
                p.length > 4 && !p[4].isEmpty() ? Instant.parse(p[4]) : null,
                p.length > 5 && !p[5].isEmpty() ? Instant.parse(p[5]) : null);
    }

    private static String num(double v) {
        if (v == Math.rint(v)) {
            return Long.toString((long) v);
        }
        return String.valueOf(Math.round(v * 100) / 100.0);
    }
}
