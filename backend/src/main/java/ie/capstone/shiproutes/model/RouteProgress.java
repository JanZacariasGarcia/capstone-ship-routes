package ie.capstone.shiproutes.model;

/** Progress of a route build, for the "23 tiles checked" line. */
public record RouteProgress(
        String stage,
        int tilesChecked,
        int daysLocated,
        int daysTotal) {}
