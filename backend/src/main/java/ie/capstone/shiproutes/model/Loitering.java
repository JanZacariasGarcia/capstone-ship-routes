package ie.capstone.shiproutes.model;

import java.time.Instant;

/** A slow-speed period at sea, from the GFW loitering events. */
public record Loitering(
        Instant start,
        Instant end,
        double lat,
        double lon,
        double hours,
        double avgSpeedKn) {}
