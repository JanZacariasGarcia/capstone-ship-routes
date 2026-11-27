package ie.capstone.shiproutes.model;

/** Status of a background route build. {@code route} is set once {@code status} is "done". */
public record RouteJobView(
        String jobId,
        String status,
        RouteProgress progress,
        String error,
        Route route) {}
