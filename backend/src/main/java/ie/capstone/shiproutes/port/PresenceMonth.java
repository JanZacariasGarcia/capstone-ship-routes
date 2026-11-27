package ie.capstone.shiproutes.port;

import java.time.YearMonth;

/** One vessel's hours inside a port's box in one month (4Wings MONTHLY, grouped by vessel). */
public record PresenceMonth(
        String vesselId,
        YearMonth month,
        String type,
        double hours,
        String name) {}
