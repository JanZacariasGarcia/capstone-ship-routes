package ie.capstone.shiproutes.model;

import java.time.LocalDate;

/** Body of POST /api/routes. {@code accuracyDeg} is optional: 10 (default), 5, 2.5 or 1.25. */
public record RouteRequest(
        String vesselId,
        LocalDate from,
        LocalDate to,
        Double accuracyDeg) {}
