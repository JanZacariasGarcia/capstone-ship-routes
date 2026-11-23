package ie.capstone.shiproutes.route;

import ie.capstone.shiproutes.geo.SeaTiles;
import ie.capstone.shiproutes.geo.Tile;
import ie.capstone.shiproutes.gfw.GfwException;
import ie.capstone.shiproutes.model.AisGap;
import ie.capstone.shiproutes.model.Loitering;
import ie.capstone.shiproutes.model.PortCall;
import ie.capstone.shiproutes.model.Route;
import ie.capstone.shiproutes.model.RoutePoint;
import ie.capstone.shiproutes.model.RouteProgress;
import ie.capstone.shiproutes.model.RouteStats;
import ie.capstone.shiproutes.route.EventSource.Kind;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Builds a ship's daily route from GFW data. GFW has no public track endpoint, so:
 *
 * <ol>
 *   <li>Port visits, AIS gaps and loitering give known positions ("anchors").
 *   <li>For each day, find the 10° tile the ship was in: start from the tile of the nearest known
 *       position and try neighbouring tiles, nearest to the direction of the next known position
 *       first, widening one ring at a time. Each lookup is one tile for one calendar month.
 *   <li>Place the ship at the tile centre for that day, weighted by hours if it touched several.
 *   <li>Optionally split each hit tile into quarters, down to the requested size, for finer
 *       positions. The fourth quarter is inferred from the hours left over, saving a call.
 * </ol>
 */
@Component
public class RouteBuilder {

    private static final Logger log = LoggerFactory.getLogger(RouteBuilder.class);

    static final double BASE_DEG = 10;
    static final int MAX_TILE_CHECKS = 2500;
    static final int ANCHOR_WINDOW_DAYS = 60;
    static final double HOURS_TOLERANCE = 1.0;
    /** A day with fewer hours than this, across all tiles found, is probably split across tiles. */
    static final double COMPLETE_HOURS = 20;

    public interface Listener {
        void update(RouteProgress progress);
    }

    private final PresenceSource presence;
    private final EventSource events;
    private final SeaTiles sea;

    public RouteBuilder(PresenceSource presence, EventSource events, SeaTiles sea) {
        this.presence = presence;
        this.events = events;
        this.sea = sea;
    }

    public Route build(String vesselId, LocalDate from, LocalDate to, double accuracyDeg, Listener listener) {
        return new Search(vesselId, from, to, accuracyDeg, listener == null ? p -> {} : listener).run();
    }

    record Anchor(LocalDate date, double lon, double lat) {}

    record Known(Tile tile, LocalDate date) {}

    record Run(LocalDate a, LocalDate b) {
        String key() {
            return a + ".." + b;
        }
    }

    private final class Search {
        final String vesselId;
        final LocalDate from;
        final LocalDate to;
        final double accuracyDeg;
        final Listener listener;
        final long t0 = System.nanoTime();

        /** 10° hits for this vessel, by day (all days returned, including outside the range). */
        final TreeMap<LocalDate, Map<Tile, PresenceRow>> hits = new TreeMap<>();
        /** Finest-level hits after refinement. */
        final TreeMap<LocalDate, Map<Tile, PresenceRow>> fine = new TreeMap<>();
        final Set<String> checked = new HashSet<>();
        final List<Anchor> anchors = new ArrayList<>();
        int tileChecks;
        int gfwCalls;
        int cacheHits;
        String stage = "Starting";
        String vesselName;

        Search(String vesselId, LocalDate from, LocalDate to, double accuracyDeg, Listener listener) {
            this.vesselId = vesselId;
            this.from = from;
            this.to = to;
            this.accuracyDeg = accuracyDeg;
            this.listener = listener;
        }

        Route run() {
            stage = "Fetching port calls, AIS gaps and loitering";
            report();
            LocalDate wideFrom = from.minusDays(ANCHOR_WINDOW_DAYS);
            LocalDate wideTo = to.plusDays(ANCHOR_WINDOW_DAYS);
            List<JsonNode> visitEvents = events(Kind.PORT_VISITS, wideFrom, wideTo);
            List<JsonNode> gapEvents = events(Kind.GAPS, from.minusDays(3), to.plusDays(3));
            List<JsonNode> loiterEvents = events(Kind.LOITERING, from, to);
            for (JsonNode e : visitEvents) {
                if (vesselName == null && e.path("vessel").hasNonNull("name")) {
                    vesselName = e.path("vessel").path("name").asString();
                }
            }

            List<PortCall> allCalls = RouteAnalysis.portCalls(visitEvents);
            List<AisGap> gaps = RouteAnalysis.gaps(gapEvents, from.minusDays(3), to.plusDays(3));
            List<Loitering> loitering = RouteAnalysis.loitering(loiterEvents, from, to);
            collectAnchors(allCalls, gaps, loitering);

            stage = "Locating the ship day by day in 10° tiles";
            report();
            seed();
            locate();

            double achieved = BASE_DEG;
            if (accuracyDeg < BASE_DEG) {
                stage = "Refining positions to about " + fmt(accuracyDeg) + "°";
                report();
                refineAll();
                achieved = accuracyDeg;
            }

            List<RoutePoint> points = points(accuracyDeg < BASE_DEG ? fine : hits);
            if (accuracyDeg < BASE_DEG) {
                achieved = points.stream().mapToDouble(RoutePoint::accuracyDeg).max().orElse(achieved);
            }
            Set<LocalDate> located = new HashSet<>();
            points.forEach(p -> located.add(p.date()));
            List<LocalDate> missing = from.datesUntil(to.plusDays(1)).filter(d -> !located.contains(d)).toList();

            List<PortCall> calls = RouteAnalysis.within(allCalls, from, to);
            Route route = new Route(
                    vesselId, vesselName, from, to, achieved, method(achieved),
                    points, missing, calls,
                    RouteAnalysis.gaps(gapEvents, from, to), loitering,
                    RouteAnalysis.legs(calls),
                    RouteAnalysis.voyages(calls, points),
                    new RouteStats(tileChecks, gfwCalls, cacheHits, round1((System.nanoTime() - t0) / 1e9)),
                    Instant.now());
            stage = "Done";
            report();
            log.info("Route {} {}..{} at {}°: {} of {} days located, {} tile checks, {} GFW calls, {} cache hits, {}s",
                    vesselId, from, to, fmt(achieved), points.size(), daysTotal(), tileChecks, gfwCalls,
                    cacheHits, route.stats().seconds());
            return route;
        }

        // -------------------------------------------------------------- data access

        List<JsonNode> events(Kind kind, LocalDate a, LocalDate b) {
            EventSource.Lookup l = events.events(kind, vesselId, a, b);
            count(l.fromCache());
            return l.events();
        }

        /** Looks up one tile-month and records the vessel's 10° rows. */
        List<PresenceRow> check(Tile tile, YearMonth month) {
            String k = tile.key() + "|" + month;
            if (!checked.add(k)) {
                return List.of();
            }
            PresenceSource.Lookup l = presence.vesselRows(tile, month, vesselId);
            tileChecks++;
            count(l.fromCache());
            if (tile.size() >= BASE_DEG) {
                for (PresenceRow r : l.rows()) {
                    hits.computeIfAbsent(r.date(), d -> new LinkedHashMap<>()).merge(tile, r, RouteBuilder::merge);
                }
            }
            report();
            if (tileChecks > MAX_TILE_CHECKS) {
                throw new IllegalStateException("Gave up after " + MAX_TILE_CHECKS + " tile lookups");
            }
            return l.rows();
        }

        boolean isChecked(Tile tile, YearMonth month) {
            return checked.contains(tile.key() + "|" + month);
        }

        void count(boolean fromCache) {
            if (fromCache) {
                cacheHits++;
            } else {
                gfwCalls++;
            }
        }

        // -------------------------------------------------------------- anchors and seeds

        void collectAnchors(List<PortCall> calls, List<AisGap> gaps, List<Loitering> loitering) {
            for (PortCall c : calls) {
                anchors.add(new Anchor(day(c.arrival()), c.lon(), c.lat()));
                anchors.add(new Anchor(day(c.departure()), c.lon(), c.lat()));
            }
            for (AisGap g : gaps) {
                anchors.add(new Anchor(day(g.start()), g.offLon(), g.offLat()));
                anchors.add(new Anchor(day(g.end()), g.onLon(), g.onLat()));
            }
            for (Loitering l : loitering) {
                anchors.add(new Anchor(day(l.start()), l.lon(), l.lat()));
            }
            anchors.sort(Comparator.comparing(Anchor::date));
        }

        /** Look up the tile of every known position inside the range, for its month. */
        void seed() {
            boolean any = false;
            for (Anchor a : anchors) {
                if (a.date().isBefore(from) || a.date().isAfter(to)) {
                    continue;
                }
                check(Tile.containing(a.lon(), a.lat(), BASE_DEG), YearMonth.from(a.date()));
                any = true;
            }
            if (!any) {
                // No known position inside the range: start from the nearest ones outside it.
                anchors.stream().filter(a -> a.date().isBefore(from)).reduce((x, y) -> y).ifPresent(a ->
                        check(Tile.containing(a.lon(), a.lat(), BASE_DEG), YearMonth.from(from)));
                anchors.stream().filter(a -> a.date().isAfter(to)).findFirst().ifPresent(a ->
                        check(Tile.containing(a.lon(), a.lat(), BASE_DEG), YearMonth.from(to)));
            }
        }

        // -------------------------------------------------------------- day-by-day search

        void locate() {
            findAllDays();
            completeDays();
        }

        /**
         * A day seen for only a few hours was probably split across tiles: the ship crossed into a
         * neighbour that the search did not need to look at. Check up to three neighbours, in the
         * direction of travel, so the day is placed by where it spent most of its time.
         */
        void completeDays() {
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                Map<Tile, PresenceRow> day = hits.get(d);
                if (day == null || hours(day) >= COMPLETE_HOURS) {
                    continue;
                }
                Tile base = mainTile(day);
                Map<Tile, PresenceRow> next = hits.get(d.plusDays(1));
                Map<Tile, PresenceRow> prev = hits.get(d.minusDays(1));
                Tile toward = null;
                if (next != null && !mainTile(next).equals(base)) {
                    toward = mainTile(next);
                } else if (prev != null && !mainTile(prev).equals(base)) {
                    toward = mainTile(prev);
                }
                if (toward == null) {
                    continue;
                }
                double[] dir = vector(base, toward);
                YearMonth month = YearMonth.from(d);
                List<Tile> cands = new ArrayList<>(base.ring(1));
                cands.removeIf(t -> !sea.isSea(t) || isChecked(t, month));
                cands.sort(Comparator.comparingDouble(t -> rank(dir, base, t)));
                for (Tile t : cands.subList(0, Math.min(3, cands.size()))) {
                    check(t, month);
                    if (hours(hits.get(d)) >= COMPLETE_HOURS) {
                        break;
                    }
                }
            }
        }

        void findAllDays() {
            Set<String> exhausted = new HashSet<>();
            while (true) {
                List<Run> runs = unlocatedRuns().stream().filter(r -> !exhausted.contains(r.key())).toList();
                if (runs.isEmpty()) {
                    return;
                }
                boolean progress = false;
                for (Run run : runs) {
                    if (extend(run, true) || extend(run, false)) {
                        progress = true;
                        break;
                    }
                    exhausted.add(run.key());
                }
                if (!progress) {
                    return;
                }
            }
        }

        List<Run> unlocatedRuns() {
            List<Run> runs = new ArrayList<>();
            LocalDate start = null;
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                boolean found = hits.containsKey(d);
                if (!found && start == null) {
                    start = d;
                } else if (found && start != null) {
                    runs.add(new Run(start, d.minusDays(1)));
                    start = null;
                }
            }
            if (start != null) {
                runs.add(new Run(start, to));
            }
            return runs;
        }

        /**
         * Tries to locate days at one end of a run, moving outward from the nearest known position
         * on that side. Returns true once any day in the run is found.
         */
        boolean extend(Run run, boolean forward) {
            LocalDate day = forward ? run.a() : run.b();
            Known origin = forward ? knownBefore(run.a().minusDays(1)) : knownAfter(run.b().plusDays(1));
            if (origin == null) {
                return false;
            }
            Known target = forward ? knownAfter(run.b().plusDays(1)) : knownBefore(run.a().minusDays(1));
            double[] dir = target != null ? vector(origin.tile(), target.tile()) : heading(origin, forward);
            long elapsed = Math.abs(ChronoUnit.DAYS.between(origin.date(), day));
            int maxRing = (int) Math.min(4, 1 + Math.ceil(elapsed * 0.9));
            YearMonth month = YearMonth.from(day);

            for (int ring = 0; ring <= maxRing; ring++) {
                List<Tile> cands = new ArrayList<>(ring == 0 ? List.of(origin.tile()) : origin.tile().ring(ring));
                cands.removeIf(t -> !sea.isSea(t) || isChecked(t, month));
                cands.sort(Comparator.comparingDouble(t -> rank(dir, origin.tile(), t)));
                for (Tile t : cands) {
                    List<PresenceRow> rows = check(t, month);
                    if (rows.stream().anyMatch(r -> !r.date().isBefore(run.a()) && !r.date().isAfter(run.b()))) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** Latest known tile on or before {@code d}: the tile the ship ended that day in, or an anchor. */
        Known knownBefore(LocalDate d) {
            Map.Entry<LocalDate, Map<Tile, PresenceRow>> e = hits.floorEntry(d);
            Anchor a = anchors.stream().filter(x -> !x.date().isAfter(d)).reduce((x, y) -> y).orElse(null);
            Known fromHits = e == null ? null : new Known(lastTile(e.getValue()), e.getKey());
            Known fromAnchor = a == null ? null : new Known(Tile.containing(a.lon(), a.lat(), BASE_DEG), a.date());
            return later(fromHits, fromAnchor);
        }

        /** Earliest known tile on or after {@code d}. */
        Known knownAfter(LocalDate d) {
            Map.Entry<LocalDate, Map<Tile, PresenceRow>> e = hits.ceilingEntry(d);
            Anchor a = anchors.stream().filter(x -> !x.date().isBefore(d)).findFirst().orElse(null);
            Known fromHits = e == null ? null : new Known(firstTile(e.getValue()), e.getKey());
            Known fromAnchor = a == null ? null : new Known(Tile.containing(a.lon(), a.lat(), BASE_DEG), a.date());
            return earlier(fromHits, fromAnchor);
        }

        Known earlier(Known x, Known y) {
            if (x == null) {
                return y;
            }
            if (y == null) {
                return x;
            }
            return y.date().isBefore(x.date()) ? y : x;
        }

        Known later(Known x, Known y) {
            if (x == null) {
                return y;
            }
            if (y == null) {
                return x;
            }
            return x.date().isBefore(y.date()) ? y : x;
        }

        /** Without a target ahead, keep the heading from the previous known position. */
        double[] heading(Known origin, boolean forward) {
            Known prev = forward ? knownBefore(origin.date().minusDays(1)) : knownAfter(origin.date().plusDays(1));
            if (prev == null) {
                return new double[] {0, 0};
            }
            return vector(prev.tile(), origin.tile());
        }

        // -------------------------------------------------------------- refinement

        void refineAll() {
            Map<String, Map<LocalDate, PresenceRow>> groups = new LinkedHashMap<>();
            Map<String, Tile> tiles = new LinkedHashMap<>();
            for (var e : hits.subMap(from, true, to, true).entrySet()) {
                for (var te : e.getValue().entrySet()) {
                    String k = te.getKey().key() + "|" + YearMonth.from(e.getKey());
                    groups.computeIfAbsent(k, x -> new TreeMap<>()).put(e.getKey(), te.getValue());
                    tiles.put(k, te.getKey());
                }
            }
            for (var g : groups.entrySet()) {
                Tile tile = tiles.get(g.getKey());
                YearMonth month = YearMonth.from(g.getValue().keySet().iterator().next());
                refine(tile, month, g.getValue());
            }
        }

        void refine(Tile tile, YearMonth month, Map<LocalDate, PresenceRow> parent) {
            if (tile.size() <= accuracyDeg + 1e-9) {
                parent.forEach((d, r) -> fine.computeIfAbsent(d, x -> new LinkedHashMap<>()).merge(tile, r, RouteBuilder::merge));
                return;
            }
            Map<LocalDate, Double> remaining = new TreeMap<>();
            parent.forEach((d, r) -> remaining.put(d, r.hours()));
            List<Tile> quarters = tile.quarters();
            for (int i = 0; i < quarters.size(); i++) {
                if (remaining.values().stream().allMatch(h -> h <= HOURS_TOLERANCE)) {
                    break;
                }
                Tile q = quarters.get(i);
                Map<LocalDate, PresenceRow> rows = new TreeMap<>();
                if (i == quarters.size() - 1) {
                    // Whatever the other three quarters did not account for is in the last one.
                    for (var e : remaining.entrySet()) {
                        if (e.getValue() > HOURS_TOLERANCE) {
                            PresenceRow p = parent.get(e.getKey());
                            rows.put(e.getKey(), new PresenceRow(vesselId, e.getKey(), e.getValue(), p.speedKn(), p.entry(), p.exit()));
                        }
                    }
                } else {
                    List<PresenceRow> found;
                    try {
                        found = check(q, month);
                    } catch (GfwException e) {
                        // Keep this tile at its coarser size rather than lose the whole route.
                        log.warn("Refining {} {} failed, keeping {}° positions: {}", tile, month, fmt(tile.size()), e.getMessage());
                        // Only the hours not yet placed in a quarter fall back to the whole tile.
                        remaining.forEach((d, h) -> {
                            if (h > HOURS_TOLERANCE) {
                                PresenceRow p = parent.get(d);
                                PresenceRow left = new PresenceRow(vesselId, d, h, p.speedKn(), p.entry(), p.exit());
                                fine.computeIfAbsent(d, x -> new LinkedHashMap<>()).merge(tile, left, RouteBuilder::merge);
                            }
                        });
                        return;
                    }
                    for (PresenceRow r : found) {
                        if (parent.containsKey(r.date())) {
                            rows.merge(r.date(), r, RouteBuilder::merge);
                        }
                    }
                }
                rows.forEach((d, r) -> remaining.merge(d, -r.hours(), Double::sum));
                if (!rows.isEmpty()) {
                    refine(q, month, rows);
                }
            }
        }

        // -------------------------------------------------------------- output

        List<RoutePoint> points(TreeMap<LocalDate, Map<Tile, PresenceRow>> source) {
            List<RoutePoint> out = new ArrayList<>();
            for (var e : source.subMap(from, true, to, true).entrySet()) {
                Map<Tile, PresenceRow> byTile = e.getValue();
                double wSum = 0, lonSum = 0, latSum = 0, speedSum = 0, maxSize = 0, hours = 0;
                Double refLon = null;
                List<String> keys = new ArrayList<>();
                for (var te : byTile.entrySet()) {
                    Tile t = te.getKey();
                    double h = Math.max(te.getValue().hours(), 0.01);
                    double lon = t.centreLon();
                    if (refLon == null) {
                        refLon = lon;
                    } else {
                        lon = refLon + Tile.deltaLon(refLon, lon);
                    }
                    wSum += h;
                    lonSum += lon * h;
                    latSum += t.centreLat() * h;
                    speedSum += te.getValue().speedKn() * h;
                    hours += te.getValue().hours();
                    maxSize = Math.max(maxSize, t.size());
                    keys.add(t.key());
                }
                out.add(new RoutePoint(e.getKey(),
                        round4(Tile.normaliseLon(lonSum / wSum)), round4(latSum / wSum),
                        round1(hours), round1(speedSum / wSum), maxSize, keys));
            }
            return out;
        }

        int daysTotal() {
            return (int) ChronoUnit.DAYS.between(from, to) + 1;
        }

        void report() {
            int located = hits.subMap(from, true, to, true).size();
            listener.update(new RouteProgress(stage, tileChecks, located, daysTotal()));
        }

        String method(double deg) {
            return "Daily GFW presence (public-global-presence, spatially aggregated report) in "
                    + fmt(deg) + "° tiles, filtered to this vessel; each day placed at the hours-weighted "
                    + "centre of the tiles it was seen in. Port calls are GFW port visits (confidence ≥ 3), "
                    + "merged when under 24 h apart.";
        }
    }

    // ------------------------------------------------------------------ helpers

    static double hours(Map<Tile, PresenceRow> day) {
        return day.values().stream().mapToDouble(PresenceRow::hours).sum();
    }

    /** The tile the ship spent most hours in that day. */
    static Tile mainTile(Map<Tile, PresenceRow> day) {
        return day.entrySet().stream()
                .max(Comparator.comparingDouble(e -> e.getValue().hours()))
                .map(Map.Entry::getKey).orElseThrow();
    }

    static PresenceRow merge(PresenceRow a, PresenceRow b) {
        double h = a.hours() + b.hours();
        double speed = h > 0 ? (a.speedKn() * a.hours() + b.speedKn() * b.hours()) / h : a.speedKn();
        return new PresenceRow(a.vesselId(), a.date(), h, speed, a.entry(), b.exit() != null ? b.exit() : a.exit());
    }

    static Tile lastTile(Map<Tile, PresenceRow> day) {
        return day.entrySet().stream()
                .max(Comparator.comparing((Map.Entry<Tile, PresenceRow> e) ->
                        e.getValue().exit() == null ? Instant.MIN : e.getValue().exit())
                        .thenComparingDouble(e -> e.getValue().hours()))
                .map(Map.Entry::getKey).orElseThrow();
    }

    static Tile firstTile(Map<Tile, PresenceRow> day) {
        return day.entrySet().stream()
                .min(Comparator.comparing((Map.Entry<Tile, PresenceRow> e) ->
                        e.getValue().entry() == null ? Instant.MAX : e.getValue().entry())
                        .thenComparingDouble(e -> -e.getValue().hours()))
                .map(Map.Entry::getKey).orElseThrow();
    }

    /**
     * Order for trying neighbours: closest to the direction of travel first. A ship leaves a tile
     * through an edge far more often than through a corner, so diagonal neighbours count as if
     * they were 60° further off course.
     */
    static double rank(double[] dir, Tile from, Tile cand) {
        double[] v = vector(from, cand);
        double dx = Math.abs(v[0]) / from.size();
        double dy = Math.abs(v[1]) / from.size();
        boolean diagonal = dx > 0.5 && dy > 0.5;
        double a = (dir[0] == 0 && dir[1] == 0) ? 0 : angle(dir, v);
        return a + (diagonal ? Math.toRadians(60) : 0) + 0.01 * Math.hypot(dx, dy);
    }

    static double[] vector(Tile a, Tile b) {
        return new double[] {Tile.deltaLon(a.centreLon(), b.centreLon()), b.centreLat() - a.centreLat()};
    }

    /** Angle in radians between two vectors (0 when either is zero). */
    static double angle(double[] u, double[] v) {
        double nu = Math.hypot(u[0], u[1]);
        double nv = Math.hypot(v[0], v[1]);
        if (nu == 0 || nv == 0) {
            return 0;
        }
        double c = (u[0] * v[0] + u[1] * v[1]) / (nu * nv);
        return Math.acos(Math.max(-1, Math.min(1, c)));
    }

    static LocalDate day(Instant i) {
        return i.atZone(ZoneOffset.UTC).toLocalDate();
    }

    static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    static double round4(double v) {
        return Math.round(v * 10_000) / 10_000.0;
    }

    static String fmt(double v) {
        return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v);
    }
}
