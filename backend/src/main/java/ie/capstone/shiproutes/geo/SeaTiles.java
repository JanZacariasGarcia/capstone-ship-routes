package ie.capstone.shiproutes.geo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * The 10° tiles that contain any sea (588 of 648), from Natural Earth land shapes. Tiles that
 * are all land are never queried. Smaller tiles are treated as sea when their 10° parent is.
 */
@Component
public class SeaTiles {

    private final Set<String> sea = new HashSet<>();

    public SeaTiles() {
        try (InputStream in = SeaTiles.class.getResourceAsStream("/sea_tiles.txt")) {
            if (in == null) {
                throw new IllegalStateException("sea_tiles.txt missing from resources");
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) {
                    sea.add(line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public boolean isSea(Tile tile) {
        Tile p = tile.size() >= 10 ? tile : tile.parent10();
        return sea.contains(Math.round(p.west()) + "," + Math.round(p.south()));
    }

    public int count() {
        return sea.size();
    }
}
