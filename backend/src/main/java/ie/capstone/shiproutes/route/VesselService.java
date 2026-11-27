package ie.capstone.shiproutes.route;

import ie.capstone.shiproutes.cache.Cache;
import ie.capstone.shiproutes.gfw.GfwClient;
import ie.capstone.shiproutes.model.VesselSummary;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Ship search and identity, from the GFW vessels API, cached for a day. */
@Service
public class VesselService {

    static final String DATASET = "public-global-vessel-identity:latest";
    static final int MAX_RESULTS = 10;

    private final GfwClient gfw;
    private final Cache cache;
    private final ObjectMapper json;

    public VesselService(GfwClient gfw, Cache cache, ObjectMapper json) {
        this.gfw = gfw;
        this.cache = cache;
        this.json = json;
    }

    /** Up to 10 identities matching a name, MMSI or IMO. */
    public List<VesselSummary> search(String query) {
        String q = query == null ? "" : query.trim();
        if (q.length() < 2) {
            return List.of();
        }
        JsonNode js = cached("search", q.toUpperCase(Locale.ROOT), () -> gfw.getJson("/v3/vessels/search", List.of(
                Map.entry("query", q),
                Map.entry("datasets[0]", DATASET),
                Map.entry("limit", Integer.toString(MAX_RESULTS)))));
        List<VesselSummary> out = new ArrayList<>();
        for (JsonNode entry : js.path("entries")) {
            out.addAll(identities(entry, null));
            if (out.size() >= MAX_RESULTS) {
                break;
            }
        }
        return out.size() > MAX_RESULTS ? out.subList(0, MAX_RESULTS) : out;
    }

    /** The identity for one GFW vessel id. */
    public Optional<VesselSummary> get(String vesselId) {
        JsonNode js = cached("vessel", vesselId, () -> gfw.getJson("/v3/vessels/" + vesselId,
                List.of(Map.entry("dataset", DATASET))));
        return identities(js, vesselId).stream().findFirst();
    }

    /**
     * One summary per self-reported identity, newest first. When {@code onlyId} is set, only that
     * identity is returned.
     */
    static List<VesselSummary> identities(JsonNode entry, String onlyId) {
        JsonNode reg = entry.path("registryInfo").path(0);
        List<VesselSummary> list = new ArrayList<>();
        for (JsonNode s : entry.path("selfReportedInfo")) {
            String id = text(s, "id");
            if (id == null || (onlyId != null && !onlyId.equals(id))) {
                continue;
            }
            list.add(new VesselSummary(
                    id,
                    text(s, "shipname"),
                    text(s, "flag"),
                    type(entry, id),
                    firstNonNull(text(s, "imo"), text(reg, "imo")),
                    text(s, "ssvid"),
                    firstNonNull(text(s, "callsign"), text(reg, "callsign")),
                    reg.hasNonNull("lengthM") ? reg.path("lengthM").asDouble() : null,
                    text(s, "transmissionDateFrom"),
                    text(s, "transmissionDateTo")));
        }
        list.sort((a, b) -> String.valueOf(b.lastSeen()).compareTo(String.valueOf(a.lastSeen())));
        return list;
    }

    private static String type(JsonNode entry, String id) {
        String fallback = null;
        for (JsonNode c : entry.path("combinedSourcesInfo")) {
            JsonNode types = c.path("shiptypes");
            if (types.isEmpty()) {
                continue;
            }
            String t = text(types.get(types.size() - 1), "name");
            if (id.equals(text(c, "vesselId"))) {
                return t;
            }
            if (fallback == null) {
                fallback = t;
            }
        }
        return fallback;
    }

    private JsonNode cached(String ns, String key, java.util.function.Supplier<JsonNode> fetch) {
        Optional<byte[]> hit = cache.get(ns, key, Duration.ofDays(1));
        if (hit.isPresent()) {
            return json.readTree(new String(hit.get(), StandardCharsets.UTF_8));
        }
        JsonNode js = fetch.get();
        cache.put(ns, key, json.writeValueAsBytes(js));
        return js;
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n == null ? null : n.path(f);
        if (v == null || v.isNull() || v.isMissingNode()) {
            return null;
        }
        String s = v.asString("");
        return s.isEmpty() ? null : s;
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }
}
