package ie.capstone.shiproutes.route;

import ie.capstone.shiproutes.cache.Cache;
import ie.capstone.shiproutes.gfw.GfwClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/** One vessel's GFW events (port visits, AIS gaps, loitering) for a date range, cached. */
@Component
public class EventSource {

    public enum Kind {
        PORT_VISITS("public-global-port-visits-events:latest"),
        GAPS("public-global-gaps-events:latest"),
        LOITERING("public-global-loitering-events:latest");

        final String dataset;

        Kind(String dataset) {
            this.dataset = dataset;
        }
    }

    private static final int PAGE = 500;

    private final GfwClient gfw;
    private final Cache cache;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    public EventSource(GfwClient gfw, Cache cache, ObjectMapper json) {
        this(gfw, cache, json, Clock.systemUTC());
    }

    EventSource(GfwClient gfw, Cache cache, ObjectMapper json, Clock clock) {
        this.gfw = gfw;
        this.cache = cache;
        this.json = json;
        this.clock = clock;
    }

    public record Lookup(List<JsonNode> events, boolean fromCache) {}

    /** All events of one kind for a vessel between two dates (inclusive), following nextOffset. */
    public Lookup events(Kind kind, String vesselId, LocalDate start, LocalDate end) {
        LocalDate today = LocalDate.now(clock);
        LocalDate endExclusive = end.plusDays(1).isAfter(today) ? today : end.plusDays(1);
        String key = kind.name().toLowerCase() + "_" + vesselId + "_" + start + "_" + endExclusive;
        Duration maxAge = endExclusive.isBefore(today.minusDays(10)) ? null : Duration.ofHours(12);
        Optional<byte[]> hit = cache.get("events", key, maxAge);
        if (hit.isPresent()) {
            JsonNode arr = json.readTree(new String(hit.get(), StandardCharsets.UTF_8));
            List<JsonNode> list = new ArrayList<>();
            arr.forEach(list::add);
            return new Lookup(list, true);
        }
        ArrayNode all = json.createArrayNode();
        int offset = 0;
        while (true) {
            JsonNode page = gfw.getJson("/v3/events", List.of(
                    Map.entry("datasets[0]", kind.dataset),
                    Map.entry("vessels[0]", vesselId),
                    Map.entry("start-date", start.toString()),
                    Map.entry("end-date", endExclusive.toString()),
                    Map.entry("limit", Integer.toString(PAGE)),
                    Map.entry("offset", Integer.toString(offset))));
            JsonNode entries = page.path("entries");
            entries.forEach(all::add);
            JsonNode next = page.path("nextOffset");
            if (entries.isEmpty() || next.isNull() || next.isMissingNode() || next.asInt() <= offset) {
                break;
            }
            offset = next.asInt();
        }
        cache.put("events", key, json.writeValueAsBytes(all));
        List<JsonNode> list = new ArrayList<>();
        all.forEach(list::add);
        return new Lookup(list, false);
    }
}
