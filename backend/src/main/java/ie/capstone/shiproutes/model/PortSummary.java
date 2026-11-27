package ie.capstone.shiproutes.model;

import java.util.List;

/** A port on the port page. {@code bbox} is west, south, east, north. */
public record PortSummary(
        String id,
        String name,
        String country,
        double[] bbox,
        boolean hasPortVisits,
        String note,
        List<Event> events) {

    public record Event(String date, String label) {}
}
