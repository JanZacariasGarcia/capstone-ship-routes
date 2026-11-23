package ie.capstone.shiproutes.model;

import java.time.Instant;
import java.util.List;

/**
 * An Asia–Europe passage: from the last port on one side to the first on the other, through any
 * calls in between (such as Suez). {@code via} is SUEZ, CAPE or UNKNOWN.
 */
public record Voyage(
        String direction,
        String fromPort,
        String fromCountry,
        String toPort,
        String toCountry,
        Instant departure,
        Instant arrival,
        double days,
        String via,
        String viaReason,
        List<String> callsBetween) {}
