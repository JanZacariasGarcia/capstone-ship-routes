package ie.capstone.shiproutes.port;

import ie.capstone.shiproutes.cache.Cache;
import ie.capstone.shiproutes.config.AppProperties;
import ie.capstone.shiproutes.gfw.GfwClient;
import ie.capstone.shiproutes.gfw.GfwException;
import ie.capstone.shiproutes.model.PortMonth;
import ie.capstone.shiproutes.model.PortMonthly;
import ie.capstone.shiproutes.model.PortStay;
import ie.capstone.shiproutes.model.PortSummary;
import ie.capstone.shiproutes.port.PortRegistry.Port;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Port data: the downloads in GFW_DATA_DIR first, so the page works without calling GFW, then the
 * months after the downloads end, fetched from GFW in the background (same boxes and calls as
 * {@code gfw_api_test.py}) and cached per port and month.
 */
@Service
public class PortService {

    private static final Logger log = LoggerFactory.getLogger(PortService.class);
    static final YearMonth FIRST = YearMonth.of(2012, 1);
    static final String NS = "ports";
    /** How far GFW's port visits and presence run behind today. */
    static final int GFW_LAG_DAYS = 5;

    private final AppProperties props;
    private final GfwClient gfw;
    private final Cache cache;
    private final ObjectMapper json;
    private final SeedLoader loader;
    private final Clock clock;
    private final Map<String, Seed> seeds = new ConcurrentHashMap<>();
    private final Map<String, String> errors = new ConcurrentHashMap<>();
    private final Set<String> refreshing = ConcurrentHashMap.newKeySet();
    private final ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "port-refresh");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public PortService(AppProperties props, GfwClient gfw, Cache cache, ObjectMapper json) {
        this(props, gfw, cache, json, Clock.systemUTC());
    }

    PortService(AppProperties props, GfwClient gfw, Cache cache, ObjectMapper json, Clock clock) {
        this.props = props;
        this.gfw = gfw;
        this.cache = cache;
        this.json = json;
        this.loader = new SeedLoader(json);
        this.clock = clock;
    }

    /** The data folder or port files are missing. */
    public static class SeedMissing extends RuntimeException {
        SeedMissing(String message) {
            super(message);
        }
    }

    /**
     * What the downloads hold. Top-up starts at the last downloaded month (it may be partial) and
     * replaces the downloads from there on.
     */
    record Seed(
            List<PortVisit> visits,
            YearMonth visitsFrom,
            List<PresenceMonth> presence,
            Set<YearMonth> presenceCovered,
            YearMonth presenceFrom) {}

    /** Downloads plus top-ups, as served. */
    record Combined(List<PortVisit> visits, List<PresenceMonth> presence, Set<YearMonth> covered,
                    List<YearMonth> missingVisits, List<YearMonth> missingPresence, LocalDate dataThrough) {}

    // ------------------------------------------------------------------ public API

    public List<PortSummary> ports() {
        return PortRegistry.PORTS.stream().map(PortService::summary).toList();
    }

    public Optional<PortMonthly> monthly(String id) {
        Optional<Port> port = PortRegistry.find(id);
        if (port.isEmpty()) {
            return Optional.empty();
        }
        Port p = port.get();
        Combined c = combined(p);
        boolean updating = maybeRefresh(p, c);
        List<PortStay> stays = PortStats.stays(c.visits());
        YearMonth to = lastCompleteMonth(c.dataThrough());
        List<PortMonth> months = PortStats.monthly(p.hasPortVisits(), stays, c.presence(), c.covered(), FIRST, to);
        Map<String, Map<String, Integer>> mix = p.hasPortVisits()
                ? PortStats.mixFromStays(stays)
                : PortStats.mixFromPresence(c.presence());
        return Optional.of(new PortMonthly(summary(p), months, mix,
                p.hasPortVisits() ? "port calls" : "presence", c.dataThrough(), updating, errors.get(p.id())));
    }

    /** Merged stays that overlap [from, to], arrival order. */
    public Optional<List<PortStay>> calls(String id, LocalDate from, LocalDate to) {
        Optional<Port> port = PortRegistry.find(id);
        if (port.isEmpty()) {
            return Optional.empty();
        }
        Instant a = from.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant b = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Combined c = combined(port.get());
        maybeRefresh(port.get(), c);
        return Optional.of(PortStats.stays(c.visits()).stream()
                .filter(s -> s.departure().isAfter(a) && s.arrival().isBefore(b))
                .toList());
    }

    // ------------------------------------------------------------------ downloads

    Seed seed(Port p) {
        return seeds.computeIfAbsent(p.id(), k -> loadSeed(p));
    }

    private Seed loadSeed(Port p) {
        String dirSetting = props.dataDir();
        if (dirSetting == null || dirSetting.isBlank()) {
            throw new SeedMissing("GFW_DATA_DIR is not set: point it at Data/GFW_test/output.");
        }
        Path dir = Path.of(dirSetting);
        if (!Files.isDirectory(dir)) {
            throw new SeedMissing("GFW_DATA_DIR (" + dir + ") is not a folder.");
        }
        long t0 = System.nanoTime();
        try {
            List<PortVisit> visits = p.hasPortVisits() ? loader.visits(dir, p.id()) : List.of();
            SeedLoader.Presence pr = loader.presence(dir, p.id());
            if (visits.isEmpty() && pr.rows().isEmpty()) {
                throw new SeedMissing("No downloaded data for " + p.name() + " in " + dir + ".");
            }
            YearMonth lastPresence = pr.rows().stream().map(PresenceMonth::month).max(YearMonth::compareTo).orElse(FIRST);
            Set<YearMonth> covered = new HashSet<>();
            for (int y : pr.years()) {
                for (int mo = 1; mo <= 12; mo++) {
                    YearMonth m = YearMonth.of(y, mo);
                    if (!m.isAfter(lastPresence)) {
                        covered.add(m);
                    }
                }
            }
            YearMonth visitsFrom = visits.stream().map(v -> PortStats.month(v.start())).max(YearMonth::compareTo).orElse(null);
            log.info("Loaded {} downloads: {} port visits, {} presence rows ({} years) in {}s", p.name(), visits.size(),
                    pr.rows().size(), pr.years().size(), String.format("%.1f", (System.nanoTime() - t0) / 1e9));
            return new Seed(visits, visitsFrom, pr.rows(), covered, pr.rows().isEmpty() ? null : lastPresence);
        } catch (IOException e) {
            throw new SeedMissing("Could not read the downloads for " + p.name() + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ combine downloads and top-ups

    Combined combined(Port p) {
        Seed s = seed(p);
        YearMonth now = YearMonth.now(clock);
        List<PortVisit> visits = new ArrayList<>();
        List<YearMonth> missingVisits = new ArrayList<>();
        if (s.visitsFrom() == null) {
            visits.addAll(s.visits());
        } else {
            for (PortVisit v : s.visits()) {
                if (PortStats.month(v.start()).isBefore(s.visitsFrom())) {
                    visits.add(v);
                }
            }
            for (YearMonth m = s.visitsFrom(); !m.isAfter(now); m = m.plusMonths(1)) {
                Optional<List<PortVisit>> top = cachedVisits(p, m);
                if (top.isPresent()) {
                    visits.addAll(top.get());
                } else {
                    missingVisits.add(m);
                    YearMonth mm = m;
                    s.visits().stream().filter(v -> PortStats.month(v.start()).equals(mm)).forEach(visits::add);
                }
            }
        }

        List<PresenceMonth> presence = new ArrayList<>();
        Set<YearMonth> covered = new TreeSet<>();
        List<YearMonth> missingPresence = new ArrayList<>();
        if (s.presenceFrom() == null) {
            presence.addAll(s.presence());
            covered.addAll(s.presenceCovered());
        } else {
            for (PresenceMonth r : s.presence()) {
                if (r.month().isBefore(s.presenceFrom())) {
                    presence.add(r);
                }
            }
            for (YearMonth m : s.presenceCovered()) {
                if (m.isBefore(s.presenceFrom())) {
                    covered.add(m);
                }
            }
            for (YearMonth m = s.presenceFrom(); !m.isAfter(now); m = m.plusMonths(1)) {
                Optional<List<PresenceMonth>> top = cachedPresence(p, m);
                if (top.isPresent()) {
                    presence.addAll(top.get());
                    covered.add(m);
                } else {
                    missingPresence.add(m);
                    YearMonth mm = m;
                    s.presence().stream().filter(r -> r.month().equals(mm)).forEach(presence::add);
                    if (s.presenceCovered().contains(m)) {
                        covered.add(m);
                    }
                }
            }
        }

        LocalDate through;
        if (missingVisits.isEmpty() && missingPresence.isEmpty()) {
            // GFW's last few days are still filling in, so a month only counts as whole once
            // these days have passed (otherwise the last day of a month plots a false drop).
            through = LocalDate.now(clock).minusDays(GFW_LAG_DAYS);
        } else {
            LocalDate lastVisit = visits.stream().map(v -> v.start().atZone(ZoneOffset.UTC).toLocalDate())
                    .max(LocalDate::compareTo).orElse(FIRST.atDay(1));
            LocalDate lastPresence = covered.stream().max(YearMonth::compareTo).map(YearMonth::atEndOfMonth)
                    .orElse(FIRST.atDay(1));
            through = p.hasPortVisits() && lastVisit.isAfter(lastPresence) ? lastVisit : lastPresence;
            if (!p.hasPortVisits()) {
                through = lastPresence;
            }
        }
        return new Combined(visits, presence, covered, missingVisits, missingPresence, through);
    }

    /** Charts stop at the last whole month, so a partial month does not look like a drop. */
    static YearMonth lastCompleteMonth(LocalDate through) {
        YearMonth m = YearMonth.from(through);
        return through.equals(m.atEndOfMonth()) ? m : m.minusMonths(1);
    }

    // ------------------------------------------------------------------ top-up from GFW

    private boolean hasToken() {
        return props.gfw() != null && props.gfw().token() != null && !props.gfw().token().isBlank();
    }

    /** Starts a background top-up if months are missing. Returns true while one is running. */
    boolean maybeRefresh(Port p, Combined c) {
        if (c.missingVisits().isEmpty() && c.missingPresence().isEmpty()) {
            return false;
        }
        if (!hasToken()) {
            errors.put(p.id(), "No GFW token, so months after the downloads cannot be fetched.");
            return false;
        }
        if (refreshing.add(p.id())) {
            List<YearMonth> mv = List.copyOf(c.missingVisits());
            List<YearMonth> mp = List.copyOf(c.missingPresence());
            pool.submit(() -> refresh(p, mv, mp));
        }
        return true;
    }

    private void refresh(Port p, List<YearMonth> visitMonths, List<YearMonth> presenceMonths) {
        try {
            for (YearMonth m : visitMonths) {
                cache.put(NS, key(p, "visits", m), json.writeValueAsBytes(fetchVisits(p, m)));
            }
            for (YearMonth m : presenceMonths) {
                cache.put(NS, key(p, "presence", m), json.writeValueAsBytes(fetchPresence(p, m)));
            }
            errors.remove(p.id());
            log.info("{}: fetched {} months of port visits and {} of presence from GFW", p.name(),
                    visitMonths.size(), presenceMonths.size());
        } catch (GfwException e) {
            log.warn("{}: top-up from GFW failed: {}", p.name(), e.getMessage());
            errors.put(p.id(), "Could not fetch the latest months from Global Fishing Watch: " + e.getMessage());
        } catch (RuntimeException e) {
            log.error("{}: top-up failed", p.name(), e);
            errors.put(p.id(), "Could not fetch the latest months: " + e.getMessage());
        } finally {
            refreshing.remove(p.id());
        }
    }

    List<PortVisit> fetchVisits(Port p, YearMonth m) {
        LocalDate start = m.atDay(1);
        LocalDate end = min(m.plusMonths(1).atDay(1), LocalDate.now(clock).plusDays(1));
        String body = "{\"datasets\":[\"public-global-port-visits-events:latest\"],\"startDate\":\"" + start
                + "\",\"endDate\":\"" + end + "\",\"geometry\":" + p.geoJson() + "}";
        Map<String, PortVisit> byId = new LinkedHashMap<>();
        int offset = 0;
        while (true) {
            JsonNode page = gfw.postJson("/v3/events", List.of(
                    Map.entry("offset", Integer.toString(offset)), Map.entry("limit", "1000")), body);
            JsonNode entries = page.path("entries");
            for (JsonNode e : entries) {
                PortVisit v = SeedLoader.visit(e);
                if (v != null && PortStats.month(v.start()).equals(m)) {
                    byId.put(v.id() != null ? v.id() : v.vesselId() + v.start(), v);
                }
            }
            JsonNode next = page.path("nextOffset");
            if (entries.isEmpty() || next.isNull() || next.isMissingNode() || next.asInt() <= offset) {
                break;
            }
            offset = next.asInt();
        }
        return new ArrayList<>(byId.values());
    }

    List<PresenceMonth> fetchPresence(Port p, YearMonth m) {
        LocalDate start = m.atDay(1);
        LocalDate end = min(m.plusMonths(1).atDay(1), LocalDate.now(clock));
        if (!end.isAfter(start)) {
            return List.of();
        }
        List<Map.Entry<String, String>> params = List.of(
                Map.entry("datasets[0]", "public-global-presence:latest"),
                Map.entry("temporal-resolution", "MONTHLY"),
                Map.entry("group-by", "VESSEL_ID"),
                Map.entry("spatial-aggregation", "true"),
                Map.entry("format", "JSON"),
                Map.entry("date-range", start + "," + end));
        List<PresenceMonth> rows = new ArrayList<>();
        gfw.report(params, "{\"geojson\":" + p.geoJson() + "}", in -> {
            loader.readReportRows(in, r -> {
                PresenceMonth pm = SeedLoader.presence(r);
                if (pm != null && pm.month().equals(m)) {
                    rows.add(pm);
                }
            });
            return null;
        });
        return rows;
    }

    private Optional<List<PortVisit>> cachedVisits(Port p, YearMonth m) {
        return cache.get(NS, key(p, "visits", m), maxAge(m)).map(b -> json.readValue(b, new TypeReference<List<PortVisit>>() {}));
    }

    private Optional<List<PresenceMonth>> cachedPresence(Port p, YearMonth m) {
        return cache.get(NS, key(p, "presence", m), maxAge(m)).map(b -> json.readValue(b, new TypeReference<List<PresenceMonth>>() {}));
    }

    private Duration maxAge(YearMonth m) {
        return m.atEndOfMonth().isBefore(LocalDate.now(clock).minusDays(10)) ? null : Duration.ofHours(12);
    }

    private static String key(Port p, String kind, YearMonth m) {
        return p.id() + "_" + kind + "_" + m;
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    static PortSummary summary(Port p) {
        return new PortSummary(p.id(), p.name(), p.country(), p.bbox(), p.hasPortVisits(), p.note(),
                p.events().stream().map(e -> new PortSummary.Event(e.date().toString(), e.label())).toList());
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }
}
