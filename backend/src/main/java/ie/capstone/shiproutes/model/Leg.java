package ie.capstone.shiproutes.model;

import java.time.Instant;

/** The passage between two consecutive port calls. */
public record Leg(
        String fromPort,
        String fromCountry,
        String toPort,
        String toCountry,
        Instant departure,
        Instant arrival,
        double days) {}
