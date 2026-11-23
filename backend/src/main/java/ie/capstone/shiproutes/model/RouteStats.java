package ie.capstone.shiproutes.model;

/** How the route was built: tile-month lookups, GFW calls made, cache hits and time taken. */
public record RouteStats(
        int tileChecks,
        int gfwCalls,
        int cacheHits,
        double seconds) {}
