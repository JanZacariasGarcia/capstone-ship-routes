package ie.capstone.shiproutes.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ie.capstone.shiproutes.geo.SeaTiles;
import ie.capstone.shiproutes.geo.Tile;
import ie.capstone.shiproutes.model.Route;
import ie.capstone.shiproutes.model.RoutePoint;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * A synthetic ship sails west across the Indian Ocean, hour by hour. A fake presence source
 * answers any tile from those hourly positions, the way GFW would.
 */
class RouteBuilderTest {

    static final String VESSEL = "test-vessel";
    static final LocalDate FROM = LocalDate.of(2023, 8, 1);
    static final LocalDate TO = LocalDate.of(2023, 8, 15);
    static final double START_LON = 104.36;
    static final double END_LON = 39.6;

    /** Hourly positions from Telok Ramunia to Mombasa. */
    static List<double[]> track() {
        List<double[]> pts = new ArrayList<>();
        int hours = (int) (TO.toEpochDay() - FROM.toEpochDay() + 1) * 24;
        for (int h = 0; h < hours; h++) {
            double f = h / (double) (hours - 1);
            double lon = START_LON + (END_LON - START_LON) * f;
            double lat = 1.38 + (-4.06 - 1.38) * f + 3 * Math.sin(f * Math.PI);
            pts.add(new double[] {h, lon, lat});
        }
        return pts;
    }

    static final List<double[]> TRACK = track();

    static LocalDate dayOf(double[] p) {
        return FROM.plusDays((long) p[0] / 24);
    }

    static final class FakePresence extends PresenceSource {
        final AtomicInteger lookups = new AtomicInteger();

        FakePresence() {
            super(null, null, null, java.time.Clock.systemUTC());
        }

        @Override
        public Lookup vesselRows(Tile tile, YearMonth month, String vesselId) {
            lookups.incrementAndGet();
            Map<LocalDate, List<double[]>> byDay = new LinkedHashMap<>();
            for (double[] p : TRACK) {
                if (tile.contains(p[1], p[2]) && YearMonth.from(dayOf(p)).equals(month)) {
                    byDay.computeIfAbsent(dayOf(p), d -> new ArrayList<>()).add(p);
                }
            }
            List<PresenceRow> rows = new ArrayList<>();
            byDay.forEach((d, list) -> {
                Instant entry = FROM.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds((long) list.get(0)[0] * 3600);
                Instant exit = FROM.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(((long) list.get(list.size() - 1)[0] + 1) * 3600);
                rows.add(new PresenceRow(vesselId, d, list.size(), 17, entry, exit));
            });
            return new Lookup(rows, false);
        }
    }

    static final class FakeEvents extends EventSource {
        FakeEvents() {
            super(null, null, null, java.time.Clock.systemUTC());
        }

        @Override
        public Lookup events(Kind kind, String vesselId, LocalDate start, LocalDate end) {
            if (kind != Kind.PORT_VISITS) {
                return new Lookup(List.of(), false);
            }
            return new Lookup(List.of(
                    RouteAnalysisTest.visit("2023-07-31T02:00:00Z", "2023-08-01T00:30:00Z", "mys-telokramunia",
                            "TELOK RAMUNIA", "MYS", 1.38, START_LON, 4),
                    RouteAnalysisTest.visit("2023-08-15T23:00:00Z", "2023-08-17T05:00:00Z", "ken-mombasa",
                            "MOMBASA", "KEN", -4.06, END_LON, 4)), false);
        }
    }

    /** Hours-weighted mean of the true hourly positions on one day. */
    static double[] trueMean(LocalDate d) {
        double lon = 0, lat = 0;
        int n = 0;
        for (double[] p : TRACK) {
            if (dayOf(p).equals(d)) {
                lon += p[1];
                lat += p[2];
                n++;
            }
        }
        return new double[] {lon / n, lat / n};
    }

    @Test
    void locatesEveryDayIn10DegreeTilesWithFewLookups() {
        FakePresence presence = new FakePresence();
        RouteBuilder b = new RouteBuilder(presence, new FakeEvents(), new SeaTiles());
        Route r = b.build(VESSEL, FROM, TO, 10, null);

        assertEquals(15, r.points().size());
        assertTrue(r.missingDays().isEmpty());
        Set<String> trueTiles = new HashSet<>();
        for (double[] p : TRACK) {
            trueTiles.add(Tile.containing(p[1], p[2], 10).key());
        }
        for (RoutePoint p : r.points()) {
            // Every tile the ship really touched that day is listed.
            Set<String> touched = new HashSet<>();
            for (double[] h : TRACK) {
                if (dayOf(h).equals(p.date())) {
                    touched.add(Tile.containing(h[1], h[2], 10).key());
                }
            }
            assertTrue(p.tiles().containsAll(touched), p.date() + ": " + p.tiles() + " vs " + touched);
            double[] m = trueMean(p.date());
            assertTrue(Math.abs(p.lon() - m[0]) <= 10 && Math.abs(p.lat() - m[1]) <= 10, "within a tile of the truth");
        }
        // A sweep would look at dozens of tiles; the directed search stays close to the ones visited.
        assertTrue(r.stats().tileChecks() <= trueTiles.size() * 3 + 4,
                r.stats().tileChecks() + " lookups for " + trueTiles.size() + " tiles");
        assertEquals(2, r.portCalls().size());
        assertEquals(1, r.legs().size());
    }

    @Test
    void refinesToAboutOneDegree() {
        RouteBuilder b = new RouteBuilder(new FakePresence(), new FakeEvents(), new SeaTiles());
        Route r = b.build(VESSEL, FROM, TO, 1.25, null);
        assertEquals(15, r.points().size());
        assertEquals(1.25, r.accuracyDeg());
        for (RoutePoint p : r.points()) {
            double[] m = trueMean(p.date());
            assertTrue(Math.abs(p.lon() - m[0]) <= 1.25 && Math.abs(p.lat() - m[1]) <= 1.25,
                    p.date() + " at " + p.lon() + "," + p.lat() + " vs " + m[0] + "," + m[1]);
        }
    }

    @Test
    void reportsProgress() {
        List<String> stages = new ArrayList<>();
        new RouteBuilder(new FakePresence(), new FakeEvents(), new SeaTiles())
                .build(VESSEL, FROM, TO, 10, p -> {
                    if (stages.isEmpty() || !stages.get(stages.size() - 1).equals(p.stage())) {
                        stages.add(p.stage());
                    }
                });
        assertEquals("Done", stages.get(stages.size() - 1));
        assertTrue(stages.contains("Locating the ship day by day in 10° tiles"));
    }
}
