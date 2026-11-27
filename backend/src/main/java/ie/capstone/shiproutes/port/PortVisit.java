package ie.capstone.shiproutes.port;

import java.time.Instant;

/** One GFW port-visit event inside a port's box. {@code type} is GFW's lower-case vessel type. */
public record PortVisit(
        String id,
        String vesselId,
        String name,
        String flag,
        String type,
        Instant start,
        Instant end,
        int confidence,
        double durationHrs) {}
