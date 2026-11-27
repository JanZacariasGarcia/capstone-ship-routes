package ie.capstone.shiproutes.port;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the GFW downloads in Data/GFW_test/output (GFW_DATA_DIR): {@code
 * events_port_visits_<port>_2012_<year>.json} and {@code presence_<port>_<year>.json}. The files
 * are streamed (Odesa's port visits are 100 MB). GFW's live answers have the same shape, so the
 * row converters are shared with the top-up.
 */
public final class SeedLoader {

    private static final Pattern VISITS = Pattern.compile("events_port_visits_(.+)_2012_(\\d{4})\\.json");
    private static final Pattern PRESENCE = Pattern.compile("presence_(.+)_(\\d{4})\\.json");

    private final ObjectMapper json;

    public SeedLoader(ObjectMapper json) {
        this.json = json;
    }

    /** Presence rows plus the years whose file exists (a missing year is "no data"). */
    public record Presence(List<PresenceMonth> rows, TreeSet<Integer> years) {}

    public List<PortVisit> visits(Path dir, String portId) throws IOException {
        Path file = null;
        int best = -1;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "events_port_visits_*.json")) {
            for (Path p : ds) {
                Matcher m = VISITS.matcher(p.getFileName().toString());
                if (m.matches() && m.group(1).equals(portId) && Integer.parseInt(m.group(2)) > best) {
                    best = Integer.parseInt(m.group(2));
                    file = p;
                }
            }
        }
        List<PortVisit> out = new ArrayList<>();
        if (file == null) {
            return out;
        }
        try (InputStream in = Files.newInputStream(file)) {
            readEvents(in, e -> {
                PortVisit v = visit(e);
                if (v != null) {
                    out.add(v);
                }
            });
        }
        return out;
    }

    public Presence presence(Path dir, String portId) throws IOException {
        List<PresenceMonth> rows = new ArrayList<>();
        TreeSet<Integer> years = new TreeSet<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "presence_*.json")) {
            for (Path p : ds) {
                Matcher m = PRESENCE.matcher(p.getFileName().toString());
                if (!m.matches() || !m.group(1).equals(portId)) {
                    continue;
                }
                years.add(Integer.parseInt(m.group(2)));
                try (InputStream in = Files.newInputStream(p)) {
                    readReportRows(in, r -> {
                        PresenceMonth pm = presence(r);
                        if (pm != null) {
                            rows.add(pm);
                        }
                    });
                }
            }
        }
        return new Presence(rows, years);
    }

    /** Calls {@code sink} for each object in the top-level "entries" array. */
    public void readEvents(InputStream in, Consumer<JsonNode> sink) throws IOException {
        try (JsonParser p = json.createParser(in)) {
            JsonToken t;
            while ((t = p.nextToken()) != null) {
                if (t == JsonToken.START_OBJECT) {
                    var arr = p.streamReadContext().getParent();
                    var root = arr == null ? null : arr.getParent();
                    if (arr != null && arr.inArray() && root != null && root.inObject() && root.getParent() != null
                            && root.getParent().inRoot() && "entries".equals(arr.getParent().currentName())) {
                        sink.accept(p.readValueAsTree());
                    }
                }
            }
        }
    }

    /** Calls {@code sink} for each row of a 4Wings report: {"entries":[{"<dataset>":[row...]}]}. */
    public void readReportRows(InputStream in, Consumer<JsonNode> sink) throws IOException {
        try (JsonParser p = json.createParser(in)) {
            JsonToken t;
            while ((t = p.nextToken()) != null) {
                if (t != JsonToken.START_OBJECT) {
                    continue;
                }
                var array = p.streamReadContext().getParent();
                var entry = array == null ? null : array.getParent();
                var entries = entry == null ? null : entry.getParent();
                if (array != null && array.inArray() && entry != null && entry.inObject()
                        && entries != null && entries.inArray()) {
                    sink.accept(p.readValueAsTree());
                }
            }
        }
    }

    static PortVisit visit(JsonNode e) {
        Instant start = instant(e.path("start").asString(""));
        Instant end = instant(e.path("end").asString(""));
        if (start == null || end == null) {
            return null;
        }
        JsonNode v = e.path("vessel");
        JsonNode pv = e.path("port_visit");
        return new PortVisit(
                text(e, "id"),
                text(v, "id"),
                text(v, "name"),
                text(v, "flag"),
                text(v, "type"),
                start,
                end,
                pv.path("confidence").asInt(0),
                pv.path("durationHrs").asDouble((end.toEpochMilli() - start.toEpochMilli()) / 3_600_000.0));
    }

    static PresenceMonth presence(JsonNode r) {
        String id = text(r, "vesselId");
        String date = r.path("date").asString("");
        if (id == null || date.length() < 7) {
            return null;
        }
        return new PresenceMonth(
                id,
                YearMonth.parse(date.substring(0, 7)),
                text(r, "vesselType"),
                r.path("hours").asDouble(0),
                text(r, "shipName"));
    }

    private static Instant instant(String s) {
        try {
            return s.isEmpty() ? null : Instant.parse(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n.path(f);
        if (v.isNull() || v.isMissingNode()) {
            return null;
        }
        String s = v.asString("");
        return s.isEmpty() ? null : s;
    }
}
