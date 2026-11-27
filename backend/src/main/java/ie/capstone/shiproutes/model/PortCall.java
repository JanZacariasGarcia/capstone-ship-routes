package ie.capstone.shiproutes.model;

import java.time.Instant;

/** A stay in port: GFW port visits (confidence 3 or more) less than 24 h apart, merged. */
public record PortCall(
        String port,
        String anchorageId,
        String country,
        double lat,
        double lon,
        Instant arrival,
        Instant departure,
        double hoursInPort,
        int visits,
        int confidence) {}
