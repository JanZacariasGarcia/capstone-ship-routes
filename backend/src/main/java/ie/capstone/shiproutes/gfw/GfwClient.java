package ie.capstone.shiproutes.gfw;

import ie.capstone.shiproutes.config.AppProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Thin client for the GFW API v3, ported from {@code gfw_api_test.py}: bearer token, a
 * browser-like User-Agent (Cloudflare rejects default agents with "error code: 1010"),
 * gzip, and retries on 429/5xx. Every call is logged and counted.
 */
@Component
public class GfwClient {

    private static final Logger log = LoggerFactory.getLogger(GfwClient.class);
    private static final String USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) gfw-capstone-client/1.0";
    private static final int ATTEMPTS = 4;
    private static final Semaphore REPORT_PERMIT = new Semaphore(1, true);

    private final HttpClient http;
    private final String baseUrl;
    private final String token;
    private final ObjectMapper json;
    private final AtomicLong calls = new AtomicLong();

    public GfwClient(AppProperties props, ObjectMapper json) {
        this.baseUrl = props.gfw() == null || props.gfw().baseUrl() == null
                ? "https://gateway.api.globalfishingwatch.org"
                : props.gfw().baseUrl().replaceAll("/+$", "");
        this.token = props.gfw() == null ? null : props.gfw().token();
        this.json = json;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .proxy(ProxySelector.getDefault())
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        if (token == null || token.isBlank()) {
            log.warn("GFW_TOKEN is not set: only cached data can be served");
        }
    }

    /** Number of calls sent to GFW since start-up (cache hits are not counted). */
    public long callCount() {
        return calls.get();
    }

    /**
     * Runs a 4Wings report. GFW lets a public token run only one report at a time ("not
     * currently enabled to perform more than one concurrent report"), so every report waits for
     * one permit and holds it until {@code reader} has consumed the response.
     */
    public <T> T report(List<Map.Entry<String, String>> params, String jsonBody, ReportReader<T> reader) {
        try {
            REPORT_PERMIT.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GfwException("Interrupted while waiting to call Global Fishing Watch", e);
        }
        try (InputStream in = open("POST", "/v3/4wings/report", params, jsonBody)) {
            return reader.read(in);
        } catch (IOException e) {
            throw new GfwException("Could not read a report from Global Fishing Watch", e);
        } finally {
            REPORT_PERMIT.release();
        }
    }

    @FunctionalInterface
    public interface ReportReader<T> {
        T read(InputStream in) throws IOException;
    }

    /** POSTs a JSON body and parses the JSON answer. */
    public JsonNode postJson(String path, List<Map.Entry<String, String>> params, String jsonBody) {
        try (InputStream in = open("POST", path, params, jsonBody)) {
            return json.readTree(in);
        } catch (IOException e) {
            throw new GfwException("Could not read the response from Global Fishing Watch", e);
        }
    }

    public JsonNode getJson(String path, List<Map.Entry<String, String>> params) {
        try (InputStream in = open("GET", path, params, null)) {
            return json.readTree(in);
        } catch (IOException e) {
            throw new GfwException("Could not read the response from Global Fishing Watch", e);
        }
    }

    /**
     * Sends a request and returns the (decompressed) body of a 2xx response. The caller must
     * close the stream. Throws {@link GfwException} for any other outcome.
     */
    public InputStream open(String method, String path, List<Map.Entry<String, String>> params, String jsonBody) {
        if (token == null || token.isBlank()) {
            throw new GfwException(0, "The server has no GFW token (GFW_TOKEN), so it cannot fetch new data.");
        }
        URI uri = URI.create(baseUrl + path + query(params));
        HttpRequest.Builder rb = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMinutes(5))
                .header("Authorization", "Bearer " + token)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .header("Accept-Encoding", "gzip");
        if (jsonBody != null) {
            rb.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
        } else {
            rb.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpRequest request = rb.build();

        GfwException last = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            long n = calls.incrementAndGet();
            long t0 = System.nanoTime();
            HttpResponse<InputStream> resp;
            try {
                resp = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                log.warn("GFW call #{}: {} {} failed: {} (attempt {}/{})", n, method, path, e.toString(), attempt, ATTEMPTS);
                last = new GfwException("Could not reach Global Fishing Watch (" + e.getMessage() + ")", e);
                sleep(attempt);
                continue;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GfwException("Interrupted while calling Global Fishing Watch", e);
            }
            int status = resp.statusCode();
            InputStream body = decode(resp);
            double secs = (System.nanoTime() - t0) / 1e9;
            if (status / 100 == 2) {
                log.info("GFW call #{}: {} {} -> {} in {}s", n, method, path, status, String.format("%.1f", secs));
                return body;
            }
            String text = readQuietly(body);
            log.warn("GFW call #{}: {} {} -> {} in {}s: {}", n, method, path, status,
                    String.format("%.1f", secs), abbreviate(text));
            last = new GfwException(status, describe(status, text));
            if (retryable(status, text)) {
                sleep(attempt);
                continue;
            }
            throw last;
        }
        throw last;
    }

    /**
     * Rate limits and gateway errors are worth retrying. So is a 404 whose body is a network error
     * inside GFW (a Go error with "Op" and "Err"), as opposed to a real "not available".
     */
    static boolean retryable(int status, String body) {
        if (status == 429 || status == 500 || status == 502 || status == 503 || status == 504 || status == 524) {
            return true;
        }
        return status == 404 && body != null && body.contains("\"Op\"") && body.contains("\"Err\"");
    }

    private static String describe(int status, String body) {
        String detail = abbreviate(body);
        return switch (status) {
            case 401, 403 -> "Global Fishing Watch refused the token (HTTP " + status + "). Check GFW_TOKEN.";
            case 404 -> "Global Fishing Watch says this data is not available (HTTP 404): " + detail;
            case 422, 400 -> "Global Fishing Watch rejected the request (HTTP " + status + "): " + detail;
            case 429 -> "Global Fishing Watch rate limit reached. Try again later.";
            default -> "Global Fishing Watch returned HTTP " + status + ": " + detail;
        };
    }

    private static InputStream decode(HttpResponse<InputStream> resp) {
        boolean gzip = resp.headers().firstValue("Content-Encoding")
                .map(v -> v.toLowerCase().contains("gzip"))
                .orElse(false);
        try {
            return gzip ? new GZIPInputStream(resp.body(), 1 << 16) : resp.body();
        } catch (IOException e) {
            return new ByteArrayInputStream(new byte[0]);
        }
    }

    private static String readQuietly(InputStream in) {
        try (in) {
            return new String(in.readNBytes(4000), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static String abbreviate(String s) {
        String one = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return one.length() > 300 ? one.substring(0, 300) + "…" : one;
    }

    private static void sleep(int attempt) {
        try {
            Thread.sleep(Math.min(30_000L, 3_000L * attempt * attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static String query(List<Map.Entry<String, String>> params) {
        if (params == null || params.isEmpty()) {
            return "";
        }
        return "?" + params.stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
