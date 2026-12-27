package io.yanmastra.quarkusBase.utils;

import io.yanmastra.quarkusBase.cache.FileKeyValueCacheStore;
import io.yanmastra.quarkusBase.cache.HotCacheSettings;
import io.yanmastra.quarkusBase.cache.InMemoryKeyValueCacheStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class KeyValueCacheUtilsTest {

    @TempDir
    static Path dir;

    static String previousCacheDirectory;

    InMemoryKeyValueCacheStore remote = new InMemoryKeyValueCacheStore();

    // Every test uses its own cache name, so tests do not see each other's data in the shared directory.
    String cache = "test-" + UUID.randomUUID();

    @BeforeAll
    static void pointCacheAtTempDirectory() {
        previousCacheDirectory = System.getProperty("cache_directory");
        System.setProperty("cache_directory", dir.toString());
    }

    @AfterAll
    static void restoreCacheDirectory() {
        if (previousCacheDirectory == null) System.clearProperty("cache_directory");
        else System.setProperty("cache_directory", previousCacheDirectory);
    }

    @AfterEach
    void backToFiles() {
        KeyValueCacheUtils.unregisterStore(remote);
        KeyValueCacheUtils.unregisterHotCache(cache);
        KeyValueCacheUtils.unregisterTtlCache(cache);
        KeyValueCacheUtils.configureHotCache(HotCacheSettings.defaults());
    }

    private FileKeyValueCacheStore files() {
        return new FileKeyValueCacheStore(dir.toString());
    }

    // --- default (file) behaviour ---

    @Test
    void savesAndFindsWithTheDefaultFileStore() {
        KeyValueCacheUtils.saveCache(cache, "k", "v");
        assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"));
        assertEquals("v", files().get(cache, "k"), "must be persisted as a local file");
    }

    @Test
    void savingABlankValueRemovesTheKey() {
        KeyValueCacheUtils.saveCache(cache, "k", "v");
        KeyValueCacheUtils.saveCache(cache, "k", "");
        assertNull(KeyValueCacheUtils.findCache(cache, "k"));
    }

    @Test
    void removeCacheRemovesTheKey() {
        KeyValueCacheUtils.saveCache(cache, "k", "v");
        KeyValueCacheUtils.removeCache(cache, "k");
        assertNull(KeyValueCacheUtils.findCache(cache, "k"));
    }

    @Test
    void blankKeyIsRejectedOnWrite() {
        assertThrows(IllegalArgumentException.class, () -> KeyValueCacheUtils.saveCache(cache, " ", "v"));
        assertThrows(IllegalArgumentException.class, () -> KeyValueCacheUtils.removeCache(cache, null));
        assertNull(KeyValueCacheUtils.findCache(cache, null));
    }

    @Test
    void asyncMethodsWorkWithTheDefaultFileStore() {
        KeyValueCacheUtils.saveCacheAsync(cache, "k", "v").await().indefinitely();
        assertEquals("v", KeyValueCacheUtils.findCacheAsync(cache, "k").await().indefinitely());

        KeyValueCacheUtils.removeCacheAsync(cache, "k").await().indefinitely();
        assertNull(KeyValueCacheUtils.findCacheAsync(cache, "k").await().indefinitely());
    }

    @Test
    void asyncBlankKeyFailsTheUniOrReturnsNull() {
        assertThrows(IllegalArgumentException.class,
                () -> KeyValueCacheUtils.saveCacheAsync(cache, "", "v").await().indefinitely());
        assertNull(KeyValueCacheUtils.findCacheAsync(cache, "").await().indefinitely());
    }

    // --- switching to another store ---

    @Test
    void registeredStoreReceivesAllReadsAndWrites() {
        KeyValueCacheUtils.registerStore(remote);

        KeyValueCacheUtils.saveCache(cache, "k", "v");

        assertEquals("v", remote.get(cache, "k"));
        assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"));
        assertNull(files().get(cache, "k"), "nothing must be written to files any more");
    }

    @Test
    void registeredStoreIsUsedByTheAsyncMethodsToo() {
        KeyValueCacheUtils.registerStore(remote);

        KeyValueCacheUtils.saveCacheAsync(cache, "k", "v").await().indefinitely();

        assertEquals("v", remote.get(cache, "k"));
        assertEquals("v", KeyValueCacheUtils.findCacheAsync(cache, "k").await().indefinitely());
    }

    @Test
    void registeringMigratesExistingFileCacheToTheNewStore() {
        KeyValueCacheUtils.saveCache(cache, "s1", "user-1");
        KeyValueCacheUtils.saveCache(cache, "s2", "user-2");

        KeyValueCacheUtils.registerStore(remote);

        assertEquals("user-1", KeyValueCacheUtils.findCache(cache, "s1"));
        assertEquals("user-2", KeyValueCacheUtils.findCache(cache, "s2"));
        assertEquals("user-1", remote.get(cache, "s1"));
        assertFalse(files().listCacheNames().contains(cache), "old file must be archived");
    }

    @Test
    void unregisteringGoesBackToFilesWithoutMigrating() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.saveCache(cache, "k", "v");
        KeyValueCacheUtils.unregisterStore(remote);

        assertNull(KeyValueCacheUtils.findCache(cache, "k"));
    }

    @Test
    void aDisabledStoreIsDrainedIntoFilesAndNotUsed() {
        remote.put(cache, "s1", "user-1");
        remote.enabled = false;

        KeyValueCacheUtils.registerStore(remote);

        assertEquals("user-1", KeyValueCacheUtils.findCache(cache, "s1"));
        assertEquals("user-1", files().get(cache, "s1"), "data must now live in a local file");
        assertTrue(remote.listCacheNames().isEmpty());
        assertEquals(Set.of(cache), remote.migratedCaches);

        KeyValueCacheUtils.saveCache(cache, "s2", "user-2");
        assertNull(remote.get(cache, "s2"), "a disabled store must not receive new writes");
    }

    @Test
    void failedMigrationDoesNotRegisterTheStore() {
        KeyValueCacheUtils.saveCache(cache, "k", "v");
        remote.failOnCache = cache;

        assertThrows(IllegalStateException.class, () -> KeyValueCacheUtils.registerStore(remote));

        assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"), "must keep serving from files");
        assertNull(remote.get(cache, "k"));
    }

    // --- hot cache ---

    @Test
    void aHotCacheServesRepeatedReadsFromMemory() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerHotCache(cache);
        KeyValueCacheUtils.saveCache(cache, "k", "v");
        remote.getCalls.set(0);

        for (int i = 0; i < 5; i++) assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"));
        assertEquals("v", KeyValueCacheUtils.findCacheAsync(cache, "k").await().indefinitely());

        assertEquals(0, remote.getCalls.get(), "a value just written must be served from memory");
    }

    @Test
    void aValueMissingFromMemoryIsLoadedOnceAndThenKept() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerHotCache(cache);
        remote.put(cache, "k", "written-by-another-instance");
        remote.getCalls.set(0);

        assertEquals("written-by-another-instance", KeyValueCacheUtils.findCache(cache, "k"));
        assertEquals("written-by-another-instance", KeyValueCacheUtils.findCache(cache, "k"));

        assertEquals(1, remote.getCalls.get());
    }

    @Test
    void aMissingValueIsRememberedForTheCheckInterval() throws InterruptedException {
        KeyValueCacheUtils.configureHotCache(new HotCacheSettings(
                Duration.ofMinutes(10), Duration.ofMillis(100), 20L * 1024 * 1024, Duration.ofMinutes(1)));
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerHotCache(cache);

        assertNull(KeyValueCacheUtils.findCache(cache, "k"));
        remote.put(cache, "k", "v");
        assertNull(KeyValueCacheUtils.findCache(cache, "k"), "still remembered as missing");
        Thread.sleep(150);
        assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"));
    }

    @Test
    void aChangeByAnotherInstanceIsSeenAfterTheCheckInterval() throws InterruptedException {
        KeyValueCacheUtils.configureHotCache(new HotCacheSettings(
                Duration.ofMinutes(10), Duration.ofMillis(50), 20L * 1024 * 1024, Duration.ofMinutes(1)));
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerHotCache(cache);
        KeyValueCacheUtils.saveCache(cache, "changed", "old");
        KeyValueCacheUtils.saveCache(cache, "removed", "v");

        remote.put(cache, "changed", "new");   // another instance changes ...
        remote.remove(cache, "removed");       // ... and removes, directly in the shared store
        assertEquals("old", KeyValueCacheUtils.findCache(cache, "changed"), "within the interval: memory copy");
        assertEquals("v", KeyValueCacheUtils.findCache(cache, "removed"), "within the interval: memory copy");

        Thread.sleep(100);
        assertEquals("new", KeyValueCacheUtils.findCache(cache, "changed"));
        assertNull(KeyValueCacheUtils.findCache(cache, "removed"));
        assertNull(KeyValueCacheUtils.findCacheAsync(cache, "removed").await().indefinitely());
    }

    @Test
    void writesAndRemovesUpdateTheMemoryCopy() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerHotCache(cache);

        KeyValueCacheUtils.saveCache(cache, "k", "v1");
        KeyValueCacheUtils.saveCache(cache, "k", "v2");
        assertEquals("v2", KeyValueCacheUtils.findCache(cache, "k"));

        KeyValueCacheUtils.removeCache(cache, "k");
        assertNull(KeyValueCacheUtils.findCache(cache, "k"));

        KeyValueCacheUtils.saveCacheAsync(cache, "k", "v3").await().indefinitely();
        assertEquals("v3", KeyValueCacheUtils.findCache(cache, "k"));
        KeyValueCacheUtils.removeCacheAsync(cache, "k").await().indefinitely();
        assertNull(KeyValueCacheUtils.findCacheAsync(cache, "k").await().indefinitely());
    }

    @Test
    void switchingStoreDropsTheMemoryCopies() {
        KeyValueCacheUtils.registerHotCache(cache);
        KeyValueCacheUtils.saveCache(cache, "k", "in-files");
        remote.put(cache, "k", "in-remote"); // newer value already in the new store; migration keeps it

        KeyValueCacheUtils.registerStore(remote);

        assertEquals("in-remote", KeyValueCacheUtils.findCache(cache, "k"));
    }

    @Test
    void unregisteringAHotCacheKeepsTheStoredValues() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerHotCache(cache);
        KeyValueCacheUtils.saveCache(cache, "k", "v");

        KeyValueCacheUtils.unregisterHotCache(cache);

        assertEquals("v", remote.get(cache, "k"));
        remote.getCalls.set(0);
        assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"));
        assertEquals(1, remote.getCalls.get(), "no longer served from memory");
    }

    // --- TTL caches ---

    private void expireNow(String key) {
        remote.put(cache, key + KeyValueCacheUtils.EXPIRY_KEY_SUFFIX, "1");
    }

    @Test
    void aValueSavedWithATtlIsReturnedUntilItExpires() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerTtlCache(cache);

        KeyValueCacheUtils.saveCache(cache, "k", "v", Duration.ofMinutes(5));
        assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"));
        assertNotNull(remote.get(cache, "k" + KeyValueCacheUtils.EXPIRY_KEY_SUFFIX), "expiry kept as a second key");

        expireNow("k");
        assertNull(KeyValueCacheUtils.findCache(cache, "k"));
        assertNull(remote.get(cache, "k"), "an expired value is removed from the store");
        assertNull(remote.get(cache, "k" + KeyValueCacheUtils.EXPIRY_KEY_SUFFIX), "and so is its expiry");
    }

    @Test
    void anExpiredValueIsRemovedByTheAsyncReadToo() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerTtlCache(cache);

        KeyValueCacheUtils.saveCacheAsync(cache, "k", "v", Duration.ofMinutes(5)).await().indefinitely();
        assertEquals("v", KeyValueCacheUtils.findCacheAsync(cache, "k").await().indefinitely());

        expireNow("k");
        assertNull(KeyValueCacheUtils.findCacheAsync(cache, "k").await().indefinitely());
        assertNull(remote.get(cache, "k"));
    }

    @Test
    void theTtlIsNotCheckedInACacheThatIsNotRegisteredForIt() {
        KeyValueCacheUtils.registerStore(remote);

        KeyValueCacheUtils.saveCache(cache, "k", "v", Duration.ofMinutes(5));
        expireNow("k");
        remote.getCalls.set(0);

        assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"));
        assertEquals(1, remote.getCalls.get(), "no extra read for the expiry");
    }

    @Test
    void savingWithoutATtlRemovesAnEarlierExpiry() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerTtlCache(cache);

        KeyValueCacheUtils.saveCache(cache, "k", "v1", Duration.ofMinutes(5));
        KeyValueCacheUtils.saveCache(cache, "k", "v2");

        assertNull(remote.get(cache, "k" + KeyValueCacheUtils.EXPIRY_KEY_SUFFIX));
        assertEquals("v2", KeyValueCacheUtils.findCache(cache, "k"));
    }

    @Test
    void removingAValueRemovesItsExpiry() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerTtlCache(cache);

        KeyValueCacheUtils.saveCache(cache, "k", "v", Duration.ofMinutes(5));
        KeyValueCacheUtils.removeCache(cache, "k");

        assertNull(remote.get(cache, "k"));
        assertNull(remote.get(cache, "k" + KeyValueCacheUtils.EXPIRY_KEY_SUFFIX));
    }

    @Test
    void aTtlMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> KeyValueCacheUtils.saveCache(cache, "k", "v", Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> KeyValueCacheUtils.saveCache(cache, "k", "v", null));
        assertThrows(IllegalArgumentException.class,
                () -> KeyValueCacheUtils.saveCacheAsync(cache, "k", "v", Duration.ofSeconds(-1)).await().indefinitely());
    }

    @Test
    void aHotTtlCacheChecksTheExpiryFromMemory() {
        KeyValueCacheUtils.registerStore(remote);
        KeyValueCacheUtils.registerHotCache(cache);
        KeyValueCacheUtils.registerTtlCache(cache);

        KeyValueCacheUtils.saveCache(cache, "k", "v", Duration.ofMinutes(5));
        remote.getCalls.set(0);

        assertEquals("v", KeyValueCacheUtils.findCache(cache, "k"));
        assertEquals(0, remote.getCalls.get(), "value and expiry both come from memory");
    }
}
