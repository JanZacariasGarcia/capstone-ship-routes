package ie.capstone.shiproutes.port;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * The ports on the port page: the boxes in {@code AREAS} (Data/GFW_test/gfw_api_test.py) and the
 * conflict dates in {@code EVENTS} (Data/GFW_test/analyse_gfw.py). Seed files are named after
 * {@link Port#id()}.
 */
public final class PortRegistry {

    private PortRegistry() {}

    public record ConflictEvent(LocalDate date, String label) {}

    /** {@code bbox} is west, south, east, north. */
    public record Port(
            String id,
            String name,
            String country,
            double[] bbox,
            boolean hasPortVisits,
            String note,
            List<ConflictEvent> events) {

        public String geoJson() {
            double w = bbox[0], s = bbox[1], e = bbox[2], n = bbox[3];
            return "{\"type\":\"Polygon\",\"coordinates\":[[[" + w + "," + s + "],[" + e + "," + s + "],["
                    + e + "," + n + "],[" + w + "," + n + "],[" + w + "," + s + "]]]}";
        }
    }

    private static ConflictEvent ev(String date, String label) {
        return new ConflictEvent(LocalDate.parse(date), label);
    }

    public static final List<Port> PORTS = List.of(
            new Port("odesa", "Odesa + Chornomorsk", "UKR", new double[] {30.55, 46.25, 30.95, 46.62}, true,
                    "Onset 24 Feb 2022; grain corridor Jul 2022 – Jul 2023",
                    List.of(ev("2014-03-01", "Crimea annexed"), ev("2022-02-24", "Full-scale invasion"),
                            ev("2023-07-17", "Grain deal ends"))),
            new Port("hodeidah", "Hodeidah", "YEM", new double[] {42.60, 14.60, 43.00, 15.00}, true,
                    "Battle of Hodeidah Jun – Dec 2018; strikes 2024",
                    List.of(ev("2015-03-26", "Saudi-led intervention"), ev("2017-11-06", "Blockade tightened"),
                            ev("2018-06-13", "Hodeidah offensive"), ev("2023-11-19", "Red Sea attacks begin"))),
            new Port("port_sudan", "Port Sudan", "SDN", new double[] {37.10, 19.50, 37.35, 19.75}, true,
                    "War from Apr 2023; drone strikes May 2025",
                    List.of(ev("2023-04-15", "SAF–RSF war"), ev("2025-05-04", "Drone strikes on port"))),
            new Port("mocimboa", "Mocímboa da Praia", "MOZ", new double[] {40.30, -11.40, 40.45, -11.25}, false,
                    "No GFW port visits 2012 – 2026: presence only. Insurgent capture of port Aug 2020",
                    List.of(ev("2017-10-05", "Insurgency begins"), ev("2020-08-12", "Port captured"))));

    public static Optional<Port> find(String id) {
        return PORTS.stream().filter(p -> p.id().equals(id)).findFirst();
    }
}
