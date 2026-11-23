package ie.capstone.shiproutes.route;

import ie.capstone.shiproutes.model.AisGap;
import ie.capstone.shiproutes.model.Leg;
import ie.capstone.shiproutes.model.Loitering;
import ie.capstone.shiproutes.model.PortCall;
import ie.capstone.shiproutes.model.RoutePoint;
import ie.capstone.shiproutes.model.Voyage;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Turns GFW events and daily points into port calls, legs and Asia–Europe voyages. */
public final class RouteAnalysis {

    /** Port visits below this confidence are dropped, as in the existing analysis. */
    static final int MIN_CONFIDENCE = 3;
    /** Visits by the same ship less than this far apart, at the same port, are one stay. */
    static final Duration MERGE_GAP = Duration.ofHours(24);
    static final double SAME_PORT_KM = 50;

    // ISO 3166 alpha-3 codes, as GFW gives anchorage flags.
    static final Set<String> ASIA = Set.of(
            "CHN", "HKG", "MAC", "TWN", "JPN", "KOR", "PRK", "VNM", "THA", "MYS", "SGP", "IDN", "PHL",
            "KHM", "MMR", "BGD", "IND", "LKA", "PAK", "MDV", "BRN", "TLS",
            "ARE", "SAU", "OMN", "QAT", "KWT", "BHR", "IRN", "IRQ");
    static final Set<String> EUROPE = Set.of(
            "GBR", "IRL", "FRA", "BEL", "NLD", "DEU", "DNK", "NOR", "SWE", "FIN", "ISL", "EST", "LVA",
            "LTU", "POL", "RUS", "ESP", "PRT", "ITA", "MLT", "GRC", "CYP", "SVN", "HRV", "MNE", "ALB",
            "BIH", "ROU", "BGR", "UKR", "GEO", "TUR", "MCO", "GIB", "FRO");

    private RouteAnalysis() {}

    enum Region { ASIA, EUROPE, OTHER }

    static Region region(String iso3) {
        if (iso3 == null) {
            return Region.OTHER;
        }
        if (ASIA.contains(iso3)) {
            return Region.ASIA;
        }
        return EUROPE.contains(iso3) ? Region.EUROPE : Region.OTHER;
    }

    // ------------------------------------------------------------------ port calls

    /** Confidence ≥ 3 port visits, sorted, with same-port visits under 24 h apart merged. */
    public static List<PortCall> portCalls(List<JsonNode> visits) {
        // Many visits carry an anchorage id but no name; borrow the name from another visit.
        Map<String, String> names = new HashMap<>();
        for (JsonNode e : visits) {
            for (String part : List.of("startAnchorage", "intermediateAnchorage", "endAnchorage")) {
                JsonNode a = e.path("port_visit").path(part);
                String id = text(a, "id");
                String name = text(a, "name");
                if (id != null && name != null) {
                    names.putIfAbsent(id, name);
                }
            }
        }
        List<PortCall> raw = new ArrayList<>();
        for (JsonNode e : visits) {
            JsonNode pv = e.path("port_visit");
            int confidence = pv.path("confidence").asInt(0);
            if (confidence < MIN_CONFIDENCE) {
                continue;
            }
            JsonNode anchorage = pv.path("startAnchorage");
            Instant start = instant(e.path("start"));
            Instant end = instant(e.path("end"));
            if (start == null || end == null) {
                continue;
            }
            double lat = e.path("position").path("lat").asDouble(anchorage.path("lat").asDouble());
            double lon = e.path("position").path("lon").asDouble(anchorage.path("lon").asDouble());
            String id = text(anchorage, "id");
            String name = text(anchorage, "name");
            if (name == null && id != null) {
                name = names.getOrDefault(id, nameFromId(id));
            }
            raw.add(new PortCall(
                    name,
                    id,
                    text(anchorage, "flag"),
                    lat, lon, start, end,
                    hours(start, end), 1, confidence));
        }
        raw.sort(Comparator.comparing(PortCall::arrival));
        List<PortCall> merged = new ArrayList<>();
        for (PortCall c : raw) {
            if (!merged.isEmpty()) {
                PortCall last = merged.get(merged.size() - 1);
                boolean close = Duration.between(last.departure(), c.arrival()).compareTo(MERGE_GAP) < 0;
                boolean samePort = km(last.lat(), last.lon(), c.lat(), c.lon()) < SAME_PORT_KM
                        || (last.anchorageId() != null && last.anchorageId().equals(c.anchorageId()));
                if (close && samePort) {
                    Instant dep = c.departure().isAfter(last.departure()) ? c.departure() : last.departure();
                    merged.set(merged.size() - 1, new PortCall(
                            last.port() != null ? last.port() : c.port(),
                            last.anchorageId(), last.country() != null ? last.country() : c.country(),
                            last.lat(), last.lon(), last.arrival(), dep,
                            hours(last.arrival(), dep), last.visits() + c.visits(),
                            Math.max(last.confidence(), c.confidence())));
                    continue;
                }
            }
            merged.add(c);
        }
        return merged;
    }

    /** "sdn-portsudan" → "PORTSUDAN": a last resort when GFW gives no anchorage name. */
    static String nameFromId(String id) {
        int dash = id.indexOf('-');
        String rest = dash >= 0 ? id.substring(dash + 1) : id;
        return rest.replaceAll("[-_]+", " ").toUpperCase(java.util.Locale.ROOT);
    }

    /** Calls that overlap [from, to] (whole days, UTC). */
    public static List<PortCall> within(List<PortCall> calls, LocalDate from, LocalDate to) {
        Instant start = from.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return calls.stream()
                .filter(c -> c.departure().isAfter(start) && c.arrival().isBefore(end))
                .toList();
    }

    // ------------------------------------------------------------------ gaps, loitering

    public static List<AisGap> gaps(List<JsonNode> events, LocalDate from, LocalDate to) {
        List<AisGap> out = new ArrayList<>();
        for (JsonNode e : events) {
            Instant start = instant(e.path("start"));
            Instant end = instant(e.path("end"));
            if (start == null || end == null || !overlaps(start, end, from, to)) {
                continue;
            }
            JsonNode g = e.path("gap");
            JsonNode off = g.path("offPosition");
            JsonNode on = g.path("onPosition");
            double offLat = off.path("lat").asDouble(e.path("position").path("lat").asDouble());
            double offLon = off.path("lon").asDouble(e.path("position").path("lon").asDouble());
            out.add(new AisGap(start, end,
                    g.path("durationHours").asDouble(hours(start, end)),
                    g.hasNonNull("distanceKm") ? g.path("distanceKm").asDouble() : null,
                    offLat, offLon,
                    on.path("lat").asDouble(offLat), on.path("lon").asDouble(offLon),
                    g.hasNonNull("intentionalDisabling") ? g.path("intentionalDisabling").asBoolean() : null));
        }
        out.sort(Comparator.comparing(AisGap::start));
        return out;
    }

    public static List<Loitering> loitering(List<JsonNode> events, LocalDate from, LocalDate to) {
        List<Loitering> out = new ArrayList<>();
        for (JsonNode e : events) {
            Instant start = instant(e.path("start"));
            Instant end = instant(e.path("end"));
            if (start == null || end == null || !overlaps(start, end, from, to)) {
                continue;
            }
            JsonNode l = e.path("loitering");
            out.add(new Loitering(start, end,
                    e.path("position").path("lat").asDouble(),
                    e.path("position").path("lon").asDouble(),
                    l.path("totalTimeHours").asDouble(hours(start, end)),
                    l.path("averageSpeedKnots").asDouble(0)));
        }
        out.sort(Comparator.comparing(Loitering::start));
        return out;
    }

    // ------------------------------------------------------------------ legs and voyages

    public static List<Leg> legs(List<PortCall> calls) {
        List<Leg> legs = new ArrayList<>();
        for (int i = 1; i < calls.size(); i++) {
            PortCall a = calls.get(i - 1);
            PortCall b = calls.get(i);
            legs.add(new Leg(a.port(), a.country(), b.port(), b.country(), a.departure(), b.arrival(),
                    days(a.departure(), b.arrival())));
        }
        return legs;
    }

    /**
     * Asia–Europe passages: from the last call on one side to the next call on the other,
     * through calls elsewhere (Egypt, East Africa...). Tagged SUEZ if the ship called in Egypt
     * or was seen in the Red Sea / Suez area, CAPE if seen off southern Africa, else UNKNOWN.
     */
    public static List<Voyage> voyages(List<PortCall> calls, List<RoutePoint> points) {
        List<Voyage> out = new ArrayList<>();
        PortCall lastSide = null;
        List<PortCall> between = new ArrayList<>();
        for (PortCall c : calls) {
            Region r = region(c.country());
            if (r == Region.OTHER) {
                if (lastSide != null) {
                    between.add(c);
                }
                continue;
            }
            if (lastSide != null && region(lastSide.country()) != r) {
                out.add(voyage(lastSide, c, between, points));
            }
            lastSide = c;
            between = new ArrayList<>();
        }
        return out;
    }

    private static Voyage voyage(PortCall from, PortCall to, List<PortCall> between, List<RoutePoint> points) {
        String direction = region(from.country()) == Region.ASIA ? "Asia → Europe" : "Europe → Asia";
        String via = "UNKNOWN";
        String reason = "No positions between the two ports in the selected dates";
        boolean egyptCall = between.stream().anyMatch(c -> "EGY".equals(c.country()));
        LocalDate d0 = from.departure().atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate d1 = to.arrival().atZone(ZoneOffset.UTC).toLocalDate();
        List<RoutePoint> during = points.stream()
                .filter(p -> !p.date().isBefore(d0) && !p.date().isAfter(d1))
                .toList();
        if (egyptCall) {
            via = "SUEZ";
            reason = "Called at " + between.stream().filter(c -> "EGY".equals(c.country()))
                    .map(PortCall::port).findFirst().orElse("an Egyptian port");
        } else if (during.stream().anyMatch(RouteAnalysis::inSuezArea)) {
            via = "SUEZ";
            reason = "Seen in the Red Sea / Suez area";
        } else if (during.stream().anyMatch(RouteAnalysis::offSouthernAfrica)) {
            via = "CAPE";
            reason = "Seen off southern Africa";
        } else if (!during.isEmpty()) {
            reason = "Positions do not pass Suez or the Cape";
        }
        List<String> names = between.stream()
                .map(c -> c.port() != null ? c.port() : c.country())
                .toList();
        return new Voyage(direction, from.port(), from.country(), to.port(), to.country(),
                from.departure(), to.arrival(), days(from.departure(), to.arrival()),
                via, reason, names);
    }

    /** Red Sea, Gulf of Suez and Suez Canal, as 10° tile centres would show them. */
    static boolean inSuezArea(RoutePoint p) {
        return p.lat() >= 12 && p.lat() <= 32 && p.lon() >= 30 && p.lon() <= 46;
    }

    /** South of 25°S between 5°E and 40°E: rounding the Cape of Good Hope. */
    static boolean offSouthernAfrica(RoutePoint p) {
        return p.lat() <= -25 && p.lon() >= 5 && p.lon() <= 40;
    }

    // ------------------------------------------------------------------ helpers

    static boolean overlaps(Instant start, Instant end, LocalDate from, LocalDate to) {
        Instant a = from.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant b = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return end.isAfter(a) && start.isBefore(b);
    }

    static double hours(Instant a, Instant b) {
        return Math.round(Duration.between(a, b).toMinutes() / 6.0) / 10.0;
    }

    static double days(Instant a, Instant b) {
        return Math.round(Duration.between(a, b).toMinutes() / 144.0) / 10.0;
    }

    static double km(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(h)));
    }

    private static Instant instant(JsonNode n) {
        String s = n.asString("");
        try {
            return s.isEmpty() ? null : Instant.parse(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNull() || v.isMissingNode() || v.asString("").isEmpty() ? null : v.asString();
    }
}
