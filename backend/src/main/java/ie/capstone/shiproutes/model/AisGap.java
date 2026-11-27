package ie.capstone.shiproutes.model;

import java.time.Instant;

/** A period with no AIS from the ship, from where it went dark to where it reappeared. */
public record AisGap(
        Instant start,
        Instant end,
        double hours,
        Double distanceKm,
        double offLat,
        double offLon,
        double onLat,
        double onLon,
        Boolean intentional) {}
