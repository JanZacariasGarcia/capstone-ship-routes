package ie.capstone.shiproutes.cache;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileCacheTest {

    @TempDir
    Path dir;

    @Test
    void roundTripsCompressedValues() {
        FileCache cache = new FileCache(dir);
        byte[] value = "hello\tworld\n".repeat(1000).getBytes(StandardCharsets.UTF_8);
        cache.put("presence", "100,-5,110,5_2023-08", value);
        assertArrayEquals(value, cache.get("presence", "100,-5,110,5_2023-08").orElseThrow());
        assertTrue(cache.get("presence", "missing").isEmpty());
    }

    @Test
    void expiresEntriesOlderThanMaxAge() throws Exception {
        FileCache cache = new FileCache(dir);
        cache.put("routes", "k", new byte[] {1, 2, 3});
        Path f = cache.file("routes", "k");
        Files.setLastModifiedTime(f, FileTime.from(Instant.now().minus(Duration.ofDays(2))));
        assertTrue(cache.get("routes", "k", Duration.ofDays(1)).isEmpty());
        assertTrue(cache.get("routes", "k", Duration.ofDays(3)).isPresent());
        assertTrue(cache.get("routes", "k").isPresent());
    }

    @Test
    void keysBecomeSafeFileNames() {
        assertTrue(FileCache.safe("a/b:c d").matches("[A-Za-z0-9._=,-]+"));
    }
}
