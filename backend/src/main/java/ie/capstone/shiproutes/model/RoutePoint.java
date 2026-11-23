package ie.capstone.shiproutes.model;

import java.time.LocalDate;
import java.util.List;

/**
 * Where the ship was on one day: the hours-weighted centre of the tiles it was seen in.
 * {@code accuracyDeg} is the size of the largest of those tiles.
 */
public record RoutePoint(
        LocalDate date,
        double lon,
        double lat,
        double hours,
        double speedKn,
        double accuracyDeg,
        List<String> tiles) {}
