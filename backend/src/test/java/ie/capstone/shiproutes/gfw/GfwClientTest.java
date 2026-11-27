package ie.capstone.shiproutes.gfw;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GfwClientTest {

    @Test
    void retriesRateLimitsAndGfwNetworkErrors() {
        assertTrue(GfwClient.retryable(429, "Too Many Requests"));
        assertTrue(GfwClient.retryable(503, ""));
        assertTrue(GfwClient.retryable(404, "{\"Op\":\"Get\",\"URL\":\"https://...\",\"Err\":{\"Op\":\"read\"}}"));
    }

    @Test
    void doesNotRetryRealNotFound() {
        assertFalse(GfwClient.retryable(404, "{\"messages\":[{\"title\":\"Temporarily unavailable\"}]}"));
        assertFalse(GfwClient.retryable(422, "bad request"));
        assertFalse(GfwClient.retryable(401, ""));
    }

    @Test
    void encodesQueryParameters() {
        assertEquals("?datasets%5B0%5D=public-global-presence%3Alatest&date-range=2023-08-01%2C2023-09-01",
                GfwClient.query(List.of(
                        Map.entry("datasets[0]", "public-global-presence:latest"),
                        Map.entry("date-range", "2023-08-01,2023-09-01"))));
    }
}
