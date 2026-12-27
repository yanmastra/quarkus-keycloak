package io.yanmastra.quarkusBase.cache;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * In-memory copy of the values of registered caches, kept in front of a {@link KeyValueCacheStore} to reduce reads
 * of local files or Redis. It never changes the store: removing an entry from memory leaves the value in the store,
 * and the next read loads it again.
 * <ul>
 *     <li>Only caches registered with {@link #register(String)} are kept in memory.</li>
 *     <li>A key that the store does not have is remembered as absent for the check interval, see
 *     {@link #isFreshAbsent}, so asking again does not reach the store.</li>
 *     <li>An entry is returned from memory while it is younger than the check interval; after that the caller reads
 *     the store again, so a change made by another instance is seen after at most one check interval.</li>
 *     <li>An entry not used for the idle TTL is removed by a sweep that runs during normal cache calls, at most once
 *     per sweep period and by one thread at a time. No background thread is used.</li>
 *     <li>Each registered cache has a memory limit; when it is exceeded, the least recently used entries are removed
 *     until the cache is down to about 90% of the limit.</li>
 * </ul>
 * Used by {@link io.yanmastra.quarkusBase.utils.KeyValueCacheUtils}; it is public only so that class can reach it.
 */
public final class HotCache {
    /** Rough memory per entry besides the key and value characters: map node, entry object, string headers. */
    static final long ENTRY_OVERHEAD_BYTES = 100;

    static final class Entry {
        final String value;
        final long size;
        /** When the value was loaded from or written to the store (clock time). */
        final long checkedAt;
        volatile long lastUsedAt;

        Entry(String value, long size, long now) {
            this.value = value;
            this.size = size;
            this.checkedAt = now;
            this.lastUsedAt = now;
        }
    }

    static final class Bucket {
        final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
        final AtomicLong bytes = new AtomicLong();
        final AtomicBoolean trimming = new AtomicBoolean();
    }

    private final Supplier<HotCacheSettings> settings;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong lastSweepAt;

    public HotCache(Supplier<HotCacheSettings> settings) {
        this(settings, System::nanoTime);
    }

    /** @param clock monotonic time in nanoseconds */
    HotCache(Supplier<HotCacheSettings> settings, LongSupplier clock) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.lastSweepAt = new AtomicLong(clock.getAsLong());
    }

    // --- registration ---

    /** Keeps the values of {@code cacheName} in memory from the next read or write on. Registering twice is harmless. */
    public void register(String cacheName) {
        Objects.requireNonNull(cacheName, "cacheName");
        buckets.computeIfAbsent(cacheName, name -> new Bucket());
    }

    /** Stops keeping {@code cacheName} in memory and drops its copies. The store is not touched. */
    public void unregister(String cacheName) {
        if (cacheName != null) buckets.remove(cacheName);
    }

    public boolean isRegistered(String cacheName) {
        return cacheName != null && buckets.containsKey(cacheName);
    }

    public Set<String> registeredCacheNames() {
        return Set.copyOf(buckets.keySet());
    }

    /** Drops every copy kept in memory; registrations stay. */
    public void clear() {
        for (Bucket bucket : buckets.values()) {
            for (Map.Entry<String, Entry> entry : bucket.entries.entrySet()) {
                removeExact(bucket, entry.getKey(), entry.getValue());
            }
        }
    }

    // --- reads and writes ---

    /** Current clock time; pass it to {@link #putLoaded} as the moment the store read started. */
    public long now() {
        return clock.getAsLong();
    }

    /**
     * @return the value kept in memory when it was checked against the store within the check interval, else
     * {@code null} (not registered, not in memory, or due for a check). A returned value counts as a use.
     */
    public String getFresh(String cacheName, String key) {
        Entry entry = freshEntry(cacheName, key);
        return entry == null ? null : entry.value;
    }

    /**
     * @return {@code true} when the store was found not to have {@code key} within the check interval, so it does not
     * need to be read again yet.
     */
    public boolean isFreshAbsent(String cacheName, String key) {
        Entry entry = freshEntry(cacheName, key);
        return entry != null && entry.value == null;
    }

    private Entry freshEntry(String cacheName, String key) {
        Bucket bucket = buckets.get(cacheName);
        if (bucket == null) return null;
        Entry entry = bucket.entries.get(key);
        if (entry == null) return null;
        long now = clock.getAsLong();
        if (now - entry.checkedAt >= settings.get().checkInterval().toNanos()) return null;
        entry.lastUsedAt = now;
        return entry;
    }

    /**
     * Keeps a value just read from the store; {@code null} means the store does not have it, which is remembered.
     * A copy written after {@code loadStartedAt} is newer than this read and is kept.
     */
    public void putLoaded(String cacheName, String key, String value, long loadStartedAt) {
        Bucket bucket = buckets.get(cacheName);
        if (bucket == null) return;
        store(bucket, key, value, loadStartedAt, false);
    }

    /** Keeps a value just written to the store; {@code null} means it was removed from the store. */
    public void put(String cacheName, String key, String value) {
        Bucket bucket = buckets.get(cacheName);
        if (bucket == null) return;
        if (value == null) {
            remove(cacheName, key);
            return;
        }
        store(bucket, key, value, 0, true);
    }

    /** Drops the copy of {@code key}; the store is not touched. */
    public void remove(String cacheName, String key) {
        Bucket bucket = buckets.get(cacheName);
        if (bucket == null) return;
        bucket.entries.computeIfPresent(key, (k, old) -> {
            bucket.bytes.addAndGet(-old.size);
            return null;
        });
    }

    private void store(Bucket bucket, String key, String value, long loadStartedAt, boolean alwaysReplace) {
        HotCacheSettings current = settings.get();
        long size = sizeOf(key, value);
        if (size > current.maxBytesPerCache()) {
            // bigger than the whole cache: serve it from the store instead
            bucket.entries.computeIfPresent(key, (k, old) -> {
                bucket.bytes.addAndGet(-old.size);
                return null;
            });
            return;
        }

        long now = clock.getAsLong();
        bucket.entries.compute(key, (k, old) -> {
            if (old != null && !alwaysReplace && old.checkedAt - loadStartedAt > 0) return old;
            bucket.bytes.addAndGet(size - (old == null ? 0 : old.size));
            return new Entry(value, size, now);
        });

        if (bucket.bytes.get() > current.maxBytesPerCache()) trim(bucket, current);
    }

    static long sizeOf(String key, String value) {
        return 2L * (key.length() + (value == null ? 0 : value.length())) + ENTRY_OVERHEAD_BYTES;
    }

    // --- clean-up ---

    /** Removes idle entries from every registered cache if the sweep period has passed. Cheap when it has not. */
    public void maybeSweep() {
        HotCacheSettings current = settings.get();
        long now = clock.getAsLong();
        long last = lastSweepAt.get();
        if (now - last < current.sweepPeriod().toNanos()) return;
        if (!lastSweepAt.compareAndSet(last, now)) return; // another thread is sweeping

        for (Bucket bucket : buckets.values()) {
            removeIdle(bucket, now, current);
        }
    }

    private void removeIdle(Bucket bucket, long now, HotCacheSettings current) {
        long idleNanos = current.idleTtl().toNanos();
        for (Map.Entry<String, Entry> entry : bucket.entries.entrySet()) {
            if (now - entry.getValue().lastUsedAt > idleNanos) {
                removeExact(bucket, entry.getKey(), entry.getValue());
            }
        }
    }

    private record Candidate(String key, Entry entry, long lastUsedAt) {
    }

    private void trim(Bucket bucket, HotCacheSettings current) {
        if (!bucket.trimming.compareAndSet(false, true)) return; // another thread is trimming this cache
        try {
            removeIdle(bucket, clock.getAsLong(), current);
            long limit = current.maxBytesPerCache();
            if (bucket.bytes.get() <= limit) return;

            long target = limit - limit / 10;
            // snapshot lastUsedAt: it may change while sorting
            List<Candidate> candidates = new ArrayList<>(bucket.entries.size());
            for (Map.Entry<String, Entry> entry : bucket.entries.entrySet()) {
                candidates.add(new Candidate(entry.getKey(), entry.getValue(), entry.getValue().lastUsedAt));
            }
            candidates.sort(Comparator.comparingLong(Candidate::lastUsedAt));
            for (Candidate candidate : candidates) {
                if (bucket.bytes.get() <= target) break;
                removeExact(bucket, candidate.key(), candidate.entry());
            }
        } finally {
            bucket.trimming.set(false);
        }
    }

    /** Removes {@code key} only if it still holds {@code entry}, so a newer value written meanwhile is kept. */
    private static void removeExact(Bucket bucket, String key, Entry entry) {
        if (bucket.entries.remove(key, entry)) bucket.bytes.addAndGet(-entry.size);
    }

    // --- for tests ---

    int size(String cacheName) {
        Bucket bucket = buckets.get(cacheName);
        return bucket == null ? 0 : bucket.entries.size();
    }

    long bytes(String cacheName) {
        Bucket bucket = buckets.get(cacheName);
        return bucket == null ? 0 : bucket.bytes.get();
    }
}
