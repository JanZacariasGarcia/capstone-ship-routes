package ie.capstone.shiproutes.model;

import java.time.Instant;

/** A stay in port: a ship's port visits (confidence 3 or more) less than 24 h apart, merged. */
public record PortStay(
        String vesselId,
        String name,
        String flag,
        String type,
        Instant arrival,
        Instant departure,
        double hours,
        int visits) {}
