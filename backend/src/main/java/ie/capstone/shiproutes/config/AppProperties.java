package ie.capstone.shiproutes.config;

import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** All settings, read from the environment (see .env.example). */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Gfw gfw,
        String dataDir,
        String cacheDir,
        String corsAllowedOrigins,
        Route route) {

    public record Gfw(String token, String baseUrl) {}

    public record Route(int maxDays, int workers) {}

    public List<String> corsOrigins() {
        if (corsAllowedOrigins == null || corsAllowedOrigins.isBlank()) {
            return List.of();
        }
        return Arrays.stream(corsAllowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
