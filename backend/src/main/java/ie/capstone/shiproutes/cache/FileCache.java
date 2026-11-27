package ie.capstone.shiproutes.cache;

import ie.capstone.shiproutes.config.AppProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Gzipped files under {@code CACHE_DIR/<namespace>/<key>.gz}. Writes are atomic. */
@Component
public class FileCache implements Cache {

    private static final Logger log = LoggerFactory.getLogger(FileCache.class);

    private final Path root;

    @Autowired
    public FileCache(AppProperties props) {
        this(Path.of(props.cacheDir() == null || props.cacheDir().isBlank() ? "./cache" : props.cacheDir()));
    }

    public FileCache(Path root) {
        this.root = root.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create cache folder " + this.root, e);
        }
        log.info("Cache folder: {}", this.root);
    }

    @Override
    public Optional<byte[]> get(String namespace, String key) {
        return get(namespace, key, null);
    }

    @Override
    public Optional<byte[]> get(String namespace, String key, Duration maxAge) {
        Path file = file(namespace, key);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            if (maxAge != null) {
                Instant written = Files.getLastModifiedTime(file).toInstant();
                if (written.plus(maxAge).isBefore(Instant.now())) {
                    return Optional.empty();
                }
            }
            try (InputStream in = new GZIPInputStream(Files.newInputStream(file), 1 << 16)) {
                return Optional.of(in.readAllBytes());
            }
        } catch (IOException e) {
            log.warn("Unreadable cache entry {}, ignoring it: {}", file, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public void put(String namespace, String key, byte[] value) {
        Path file = file(namespace, key);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), ".tmp-", ".gz");
            ByteArrayOutputStream buf = new ByteArrayOutputStream(Math.max(1024, value.length / 6));
            try (OutputStream out = new GZIPOutputStream(buf, 1 << 16)) {
                out.write(value);
            }
            Files.write(tmp, buf.toByteArray());
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.warn("Could not write cache entry {}: {}", file, e.getMessage());
        }
    }

    Path file(String namespace, String key) {
        return root.resolve(safe(namespace)).resolve(safe(key) + ".gz");
    }

    /** Keeps keys readable but safe as file names. */
    static String safe(String s) {
        String cleaned = s.replaceAll("[^A-Za-z0-9._=,-]", "_");
        if (cleaned.length() > 180) {
            cleaned = cleaned.substring(0, 140) + "-" + Integer.toHexString(s.hashCode());
        }
        return cleaned;
    }
}
