package ie.capstone.shiproutes.cache;

import java.time.Duration;
import java.util.Optional;

/**
 * Key-value store for GFW responses and finished routes. The only implementation today keeps
 * files on disk; once deployed (Render wipes its free disk) it can be swapped for a database
 * without touching the callers.
 */
public interface Cache {

    /** Returns the stored bytes, if present. */
    Optional<byte[]> get(String namespace, String key);

    /** Returns the stored bytes if present and younger than {@code maxAge}. */
    Optional<byte[]> get(String namespace, String key, Duration maxAge);

    void put(String namespace, String key, byte[] value);
}
