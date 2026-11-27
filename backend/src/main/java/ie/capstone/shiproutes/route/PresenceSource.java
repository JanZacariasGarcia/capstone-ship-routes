package ie.capstone.shiproutes.route;

import ie.capstone.shiproutes.cache.Cache;
import ie.capstone.shiproutes.geo.Tile;
import ie.capstone.shiproutes.gfw.GfwClient;
import ie.capstone.shiproutes.gfw.GfwException;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Daily presence of every vessel in one tile for one calendar month. A tile-month is fetched
 * once and cached for all vessels, so other ships and repeat requests reuse it.
 */
@Component
public class PresenceSource {

    static final String NAMESPACE = "presence";
    /**
     * GFW lets a public token run only one report at a time ("not currently enabled to perform
     * more than one concurrent report"), so every report call waits for this permit and holds
     * it until the response is fully read.
     */
    private static final Semaphore REPORT_PERMIT = new Semaphore(1, true);
    static final LocalDate FIRST_DAY = LocalDate.of(2012, 1, 1);

    private final GfwClient gfw;
    private final Cache cache;
    private final ObjectMapper json;
    private final Clock clock;
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    @Autowired
    public PresenceSource(GfwClient gfw, Cache cache, ObjectMapper json) {
        this(gfw, cache, json, Clock.systemUTC());
    }

    PresenceSource(GfwClient gfw, Cache cache, ObjectMapper json, Clock clock) {
        this.gfw = gfw;
        this.cache = cache;
        this.json = json;
        this.clock = clock;
    }

    /** Result of a lookup: the vessel's rows, and whether GFW had to be called. */
    public record Lookup(List<PresenceRow> rows, boolean fromCache) {}

    /** The given vessel's rows in this tile-month (empty if it was never there). */
    public Lookup vesselRows(Tile tile, YearMonth month, String vesselId) {
        LocalDate start = month.atDay(1);
        LocalDate today = LocalDate.now(clock);
        if (start.isAfter(today) || month.atEndOfMonth().isBefore(FIRST_DAY)) {
            return new Lookup(List.of(), true);
        }
        String key = tile.key() + "_" + month;
        Object lock = locks.computeIfAbsent(key, k -> new Object());
        synchronized (lock) {
            Optional<byte[]> hit = cache.get(NAMESPACE, key, maxAge(month, today));
            byte[] data;
            boolean fromCache = hit.isPresent();
            if (fromCache) {
                data = hit.get();
            } else {
                data = fetch(tile, month, today);
                cache.put(NAMESPACE, key, data);
            }
            return new Lookup(filter(data, vesselId), fromCache);
        }
    }

    /** Recent months are still filling in at GFW, so their cache expires. */
    static Duration maxAge(YearMonth month, LocalDate today) {
        return month.atEndOfMonth().isBefore(today.minusDays(10)) ? null : Duration.ofHours(12);
    }

    private byte[] fetch(Tile tile, YearMonth month, LocalDate today) {
        LocalDate start = month.atDay(1);
        LocalDate end = month.plusMonths(1).atDay(1);
        if (end.isAfter(today)) {
            end = today;
        }
        if (!end.isAfter(start)) {
            return new byte[0];
        }
        List<Map.Entry<String, String>> params = List.of(
                Map.entry("datasets[0]", "public-global-presence:latest"),
                Map.entry("temporal-resolution", "DAILY"),
                Map.entry("group-by", "VESSEL_ID"),
                Map.entry("spatial-aggregation", "true"),
                Map.entry("format", "JSON"),
                Map.entry("date-range", start + "," + end));
        String body = "{\"geojson\":" + tile.geoJson() + "}";
        StringBuilder out = new StringBuilder(1 << 16);
        try {
            REPORT_PERMIT.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GfwException("Interrupted while waiting to call Global Fishing Watch", e);
        }
        try (InputStream in = gfw.open("POST", "/v3/4wings/report", params, body);
             JsonParser p = json.createParser(in)) {
            JsonToken t;
            while ((t = p.nextToken()) != null) {
                if (t == JsonToken.START_OBJECT && isRow(p)) {
                    JsonNode row = p.readValueAsTree();
                    PresenceRow r = toRow(row, month);
                    if (r != null) {
                        out.append(r.toLine()).append('\n');
                    }
                }
            }
        } catch (IOException e) {
            throw new GfwException("Could not read a presence report from Global Fishing Watch", e);
        } finally {
            REPORT_PERMIT.release();
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The report is {@code {"entries":[{"<dataset>":[row, row, ...]}]}}: a row is an object in
     * an array, inside an object, inside an array.
     */
    private static boolean isRow(JsonParser p) {
        var array = p.streamReadContext().getParent();
        if (array == null || !array.inArray()) {
            return false;
        }
        var entry = array.getParent();
        if (entry == null || !entry.inObject()) {
            return false;
        }
        var entries = entry.getParent();
        return entries != null && entries.inArray();
    }

    private static PresenceRow toRow(JsonNode row, YearMonth month) {
        String id = row.path("vesselId").asString("");
        String date = row.path("date").asString("");
        if (id.isEmpty() || date.length() < 10) {
            return null;
        }
        LocalDate d = LocalDate.parse(date.substring(0, 10));
        if (!YearMonth.from(d).equals(month)) {
            return null;
        }
        return new PresenceRow(
                id,
                d,
                row.path("hours").asDouble(0),
                row.path("speed").asDouble(0),
                instant(row.path("entryTimestamp").asString("")),
                instant(row.path("exitTimestamp").asString("")));
    }

    private static Instant instant(String s) {
        try {
            return s.isEmpty() ? null : Instant.parse(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<PresenceRow> filter(byte[] data, String vesselId) {
        List<PresenceRow> rows = new ArrayList<>();
        String prefix = vesselId + "\t";
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new ByteArrayInputStream(data), StandardCharsets.UTF_8), 1 << 16)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith(prefix)) {
                    rows.add(PresenceRow.fromLine(line));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return rows;
    }
}
