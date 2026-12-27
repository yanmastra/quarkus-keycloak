package io.yanmastra.quarkusBase.cache;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class HotCacheTest {

    static final long SECOND = Duration.ofSeconds(1).toNanos();

    final AtomicLong time = new AtomicLong(1_000 * SECOND);
    HotCacheSettings settings = new HotCacheSettings(
            Duration.ofMinutes(10), Duration.ofMinutes(1), 20L * 1024 * 1024, Duration.ofMinutes(1));
    final HotCache hot = new HotCache(() -> settings, time::get);

    void advance(Duration duration) {
        time.addAndGet(duration.toNanos());
    }

    // --- registration ---

    @Test
    void anUnregisteredCacheIsNotKept() {
        hot.put("c", "k", "v");
        assertNull(hot.getFresh("c", "k"));
        assertFalse(hot.isRegistered("c"));
    }

    @Test
    void registeringTwiceKeepsTheCopies() {
        hot.register("c");
        hot.put("c", "k", "v");
        hot.register("c");
        assertEquals("v", hot.getFresh("c", "k"));
    }

    @Test
    void unregisteringDropsTheCopies() {
        hot.register("c");
        hot.put("c", "k", "v");
        hot.unregister("c");
        hot.register("c");
        assertNull(hot.getFresh("c", "k"));
    }

    @Test
    void clearDropsCopiesButKeepsRegistrations() {
        hot.register("c");
        hot.put("c", "k", "v");
        hot.clear();
        assertTrue(hot.isRegistered("c"));
        assertNull(hot.getFresh("c", "k"));
        assertEquals(0, hot.bytes("c"));
    }

    // --- check interval ---

    @Test
    void aValueIsServedFromMemoryWithinTheCheckInterval() {
        hot.register("c");
        hot.put("c", "k", "v");
        advance(Duration.ofSeconds(59));
        assertEquals("v", hot.getFresh("c", "k"));
    }

    @Test
    void aValueOlderThanTheCheckIntervalMustBeReadAgain() {
        hot.register("c");
        hot.put("c", "k", "v");
        advance(Duration.ofSeconds(60));
        assertNull(hot.getFresh("c", "k"), "due for a check against the store");
    }

    @Test
    void readingDoesNotPostponeTheCheck() {
        hot.register("c");
        hot.put("c", "k", "v");
        for (int i = 0; i < 6; i++) {
            advance(Duration.ofSeconds(10));
            hot.getFresh("c", "k");
        }
        assertNull(hot.getFresh("c", "k"), "frequent use must not keep an unchecked value forever");
    }

    @Test
    void aLoadedValueRestartsTheCheckInterval() {
        hot.register("c");
        hot.put("c", "k", "old");
        advance(Duration.ofSeconds(61));
        hot.putLoaded("c", "k", "new", hot.now());
        assertEquals("new", hot.getFresh("c", "k"));
    }

    @Test
    void aLoadedNullReplacesTheCopyWithAnAbsentMark() {
        hot.register("c");
        hot.put("c", "k", "v");
        advance(Duration.ofSeconds(61));
        hot.putLoaded("c", "k", null, hot.now());
        assertNull(hot.getFresh("c", "k"));
        assertTrue(hot.isFreshAbsent("c", "k"));
        assertEquals(HotCache.sizeOf("k", null), hot.bytes("c"));
    }

    @Test
    void anAbsentMarkIsCheckedAgainAfterTheCheckInterval() {
        hot.register("c");
        hot.putLoaded("c", "k", null, hot.now());
        advance(Duration.ofSeconds(59));
        assertTrue(hot.isFreshAbsent("c", "k"));
        advance(Duration.ofSeconds(1));
        assertFalse(hot.isFreshAbsent("c", "k"));
    }

    @Test
    void aWriteReplacesAnAbsentMark() {
        hot.register("c");
        hot.putLoaded("c", "k", null, hot.now());
        hot.put("c", "k", "v");
        assertFalse(hot.isFreshAbsent("c", "k"));
        assertEquals("v", hot.getFresh("c", "k"));
    }

    @Test
    void aSlowLoadDoesNotReplaceANewerWrite() {
        hot.register("c");
        long loadStarted = hot.now();
        advance(Duration.ofMillis(5));
        hot.put("c", "k", "written");
        hot.putLoaded("c", "k", "loaded-before-the-write", loadStarted);
        assertEquals("written", hot.getFresh("c", "k"));

        hot.putLoaded("c", "k", null, loadStarted);
        assertEquals("written", hot.getFresh("c", "k"), "a stale 'not found' must not drop a newer write");
    }

    @Test
    void putNullRemoves() {
        hot.register("c");
        hot.put("c", "k", "v");
        hot.put("c", "k", null);
        assertNull(hot.getFresh("c", "k"));
        assertEquals(0, hot.bytes("c"));
    }

    // --- idle TTL and sweep ---

    @Test
    void anIdleEntryIsRemovedByTheNextSweep() {
        hot.register("c");
        hot.put("c", "idle", "v");
        advance(Duration.ofMinutes(11));
        hot.maybeSweep();
        assertEquals(0, hot.size("c"));
        assertEquals(0, hot.bytes("c"));
    }

    @Test
    void aReadKeepsTheEntryInMemory() {
        hot.register("c");
        hot.put("c", "used", "v");
        hot.put("c", "idle", "v");
        for (int i = 0; i < 11; i++) {
            advance(Duration.ofSeconds(59));
            if (hot.getFresh("c", "used") == null) hot.putLoaded("c", "used", "v", hot.now());
        }
        hot.maybeSweep();
        assertEquals(1, hot.size("c"));
        assertNotNull(hot.getFresh("c", "used"));
    }

    @Test
    void theSweepRunsAtMostOncePerSweepPeriod() {
        hot.register("c");
        hot.maybeSweep(); // too early: the sweep period has not passed since start
        advance(Duration.ofMinutes(1));
        hot.maybeSweep(); // sweeps, nothing to remove
        hot.put("c", "k", "v");
        advance(Duration.ofMinutes(10).plusSeconds(1));
        settings = new HotCacheSettings(Duration.ofMinutes(10), Duration.ofMinutes(1), 20L * 1024 * 1024, Duration.ofHours(1));
        hot.maybeSweep();
        assertEquals(1, hot.size("c"), "sweep period not over yet, so the idle entry is still there");
    }

    // --- size limit ---

    @Test
    void theLeastRecentlyUsedEntriesAreRemovedWhenTheCacheIsFull() {
        long entrySize = HotCache.sizeOf("k0", "0123456789");
        settings = new HotCacheSettings(Duration.ofMinutes(10), Duration.ofMinutes(1), entrySize * 10, Duration.ofMinutes(1));
        hot.register("c");
        for (int i = 0; i < 10; i++) {
            hot.put("c", "k" + i, "0123456789");
            advance(Duration.ofSeconds(1));
        }
        hot.getFresh("c", "k0"); // k0 becomes the most recently used

        hot.put("c", "kX", "0123456789"); // 11 entries: over the limit

        assertTrue(hot.bytes("c") <= entrySize * 9, "trimmed to about 90% of the limit");
        assertNotNull(hot.getFresh("c", "k0"));
        assertNotNull(hot.getFresh("c", "kX"));
        assertNull(hot.getFresh("c", "k1"), "least recently used goes first");
    }

    @Test
    void aValueBiggerThanTheLimitIsNotKept() {
        settings = new HotCacheSettings(Duration.ofMinutes(10), Duration.ofMinutes(1), 200, Duration.ofMinutes(1));
        hot.register("c");
        hot.put("c", "k", "x".repeat(100));
        assertNull(hot.getFresh("c", "k"));
        assertEquals(0, hot.bytes("c"));
    }

    @Test
    void theLimitIsPerCache() {
        long entrySize = HotCache.sizeOf("k0", "0123456789");
        settings = new HotCacheSettings(Duration.ofMinutes(10), Duration.ofMinutes(1), entrySize * 2, Duration.ofMinutes(1));
        hot.register("a");
        hot.register("b");
        hot.put("a", "k0", "0123456789");
        hot.put("a", "k1", "0123456789");
        hot.put("b", "k0", "0123456789");
        hot.put("b", "k1", "0123456789");
        assertEquals(2, hot.size("a"));
        assertEquals(2, hot.size("b"));
    }

    @Test
    void replacingAValueKeepsTheByteCountRight() {
        hot.register("c");
        hot.put("c", "k", "short");
        hot.put("c", "k", "a longer value");
        assertEquals(HotCache.sizeOf("k", "a longer value"), hot.bytes("c"));
        hot.remove("c", "k");
        assertEquals(0, hot.bytes("c"));
    }
}
