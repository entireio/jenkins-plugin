package io.jenkins.plugins.entire.webhook;

import java.time.Clock;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Remembers keys until they expire, holding at most {@code capacity} of them. */
final class ExpiringSet {
    enum Result {
        ADDED,
        PRESENT,
        FULL
    }

    private final int capacity;
    private final boolean evictOldestWhenFull;
    private final Clock clock;
    private final LinkedHashMap<String, Instant> entries = new LinkedHashMap<>();

    /**
     * @param evictOldestWhenFull forget the oldest key to make room; otherwise a full set refuses new keys
     */
    ExpiringSet(int capacity, boolean evictOldestWhenFull, Clock clock) {
        this.capacity = capacity;
        this.evictOldestWhenFull = evictOldestWhenFull;
        this.clock = clock;
    }

    synchronized Result add(String key, Instant until) {
        Instant now = clock.instant();
        Instant expires = entries.get(key);
        if (expires != null && now.isBefore(expires)) {
            return Result.PRESENT;
        }
        if (expires == null && entries.size() >= capacity) {
            entries.values().removeIf(e -> !now.isBefore(e));
            if (entries.size() >= capacity) {
                if (!evictOldestWhenFull) {
                    return Result.FULL;
                }
                Iterator<Map.Entry<String, Instant>> oldest = entries.entrySet().iterator();
                oldest.next();
                oldest.remove();
            }
        }
        entries.put(key, until);
        return Result.ADDED;
    }

    synchronized int size() {
        return entries.size();
    }
}
