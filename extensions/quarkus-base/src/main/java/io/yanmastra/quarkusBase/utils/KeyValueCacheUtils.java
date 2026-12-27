package io.yanmastra.quarkusBase.utils;

import io.smallrye.mutiny.Uni;
import io.yanmastra.quarkusBase.cache.FileKeyValueCacheStore;
import io.yanmastra.quarkusBase.cache.HotCache;
import io.yanmastra.quarkusBase.cache.HotCacheSettings;
import io.yanmastra.quarkusBase.cache.KeyValueCacheMigrator;
import io.yanmastra.quarkusBase.cache.KeyValueCacheStore;
import org.apache.commons.lang3.StringUtils;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simple key/value cache grouped by cache name.
 * <p>
 * By default the data is kept in encrypted local files ({@link FileKeyValueCacheStore}). An extension such as
 * {@code quarkus-redis-cache} can switch the storage by calling {@link #registerStore(KeyValueCacheStore)}; callers
 * of this class do not change. Data left in the previous storage is migrated automatically on registration.
 * <p>
 * The blocking methods ({@link #saveCache}, {@link #findCache}, {@link #removeCache}) must not be called from the
 * event loop when a non-file store is registered; use the {@code *Async} variants there.
 * <p>
 * <b>Hot cache.</b> Caches registered with {@link #registerHotCache(String)} also keep their values in memory, so
 * most reads do not reach the files or Redis. A value is re-read from the store once it is older than the check
 * interval (a key that was not found is remembered for the same time), and dropped from memory when not used for
 * the idle TTL; see {@link HotCacheSettings}. Settings are read
 * from {@code kvcache.hot.*} properties or set with {@link #configureHotCache(HotCacheSettings)}.
 * <p>
 * <b>Expiry.</b> Values never expire unless they are saved with {@link #saveCache(String, String, String, Duration)}
 * in a cache registered with {@link #registerTtlCache(String)}. The expiry time is kept as a second key next to the
 * value; reading an expired value removes both and returns {@code null}.
 */
public class KeyValueCacheUtils {
    private static final Logger logger = Logger.getLogger(KeyValueCacheUtils.class.getName());

    /** Suffix of the second key that holds the expiry time (epoch milliseconds) of a value saved with a TTL. */
    static final String EXPIRY_KEY_SUFFIX = "::expires-at";

    // Lazy holder — nothing is created until the first cache access
    private static class FileStoreHolder {
        static final FileKeyValueCacheStore INSTANCE = new FileKeyValueCacheStore();
    }

    private static volatile KeyValueCacheStore registeredStore = null;

    private static final Object hotSettingsLock = new Object();
    private static volatile HotCacheSettings hotSettings = null;
    private static final HotCache hot = new HotCache(KeyValueCacheUtils::hotSettings);
    private static final Set<String> ttlCaches = ConcurrentHashMap.newKeySet();

    // --- store selection ---

    /**
     * Makes {@code store} the storage for all caches, after moving any data still kept in local files into it.
     * If the store reports {@link KeyValueCacheStore#isEnabled()} as {@code false}, it is not used; instead its
     * content is moved back into local files (the "migrate back" path).
     * Values kept in memory by the hot cache are dropped, so they are read again from the new storage.
     *
     * @throws IllegalStateException when the migration fails, in which case the store is not registered.
     */
    public static synchronized void registerStore(KeyValueCacheStore store) {
        Objects.requireNonNull(store, "store");
        FileKeyValueCacheStore files = FileStoreHolder.INSTANCE;
        String storeName = store.getClass().getSimpleName();

        if (store.isEnabled()) {
            KeyValueCacheMigrator.migrate(files, "local files", store, storeName, store);
            registeredStore = store;
            logger.infof("Key/value cache is now stored in %s", storeName);
        } else {
            KeyValueCacheMigrator.migrate(store, storeName, files, "local files", store);
            registeredStore = null;
            logger.infof("Key/value cache is stored in local files (%s is disabled)", storeName);
        }
        hot.clear();
    }

    /** Goes back to local files without migrating; mainly for shutdown and tests. */
    public static synchronized void unregisterStore(KeyValueCacheStore store) {
        if (registeredStore == store) {
            registeredStore = null;
            hot.clear();
        }
    }

    private static KeyValueCacheStore store() {
        KeyValueCacheStore store = registeredStore;
        return store != null ? store : FileStoreHolder.INSTANCE;
    }

    // --- hot cache ---

    /** Keeps the values of {@code cacheName} in memory too. Registering twice is harmless. */
    public static void registerHotCache(String cacheName) {
        if (StringUtils.isBlank(cacheName)) throw new IllegalArgumentException("cacheName can't be empty");
        hot.register(cacheName);
    }

    /** Stops keeping {@code cacheName} in memory and drops its copies; the stored values are not touched. */
    public static void unregisterHotCache(String cacheName) {
        hot.unregister(cacheName);
    }

    public static Set<String> hotCacheNames() {
        return hot.registeredCacheNames();
    }

    /** Replaces the hot cache settings; they apply to all hot caches from the next call on. */
    public static void configureHotCache(HotCacheSettings settings) {
        Objects.requireNonNull(settings, "settings");
        synchronized (hotSettingsLock) {
            hotSettings = settings;
        }
    }

    public static HotCacheSettings hotCacheSettings() {
        return hotSettings();
    }

    private static HotCacheSettings hotSettings() {
        HotCacheSettings settings = hotSettings;
        if (settings != null) return settings;
        synchronized (hotSettingsLock) {
            if (hotSettings == null) hotSettings = HotCacheSettings.fromConfig();
            return hotSettings;
        }
    }

    // --- expiry ---

    /**
     * Lets values of {@code cacheName} saved with {@link #saveCache(String, String, String, Duration)} expire.
     * In other caches the expiry is not checked, which saves one store read per {@link #findCache}.
     */
    public static void registerTtlCache(String cacheName) {
        if (StringUtils.isBlank(cacheName)) throw new IllegalArgumentException("cacheName can't be empty");
        ttlCaches.add(cacheName);
    }

    public static void unregisterTtlCache(String cacheName) {
        if (cacheName != null) ttlCaches.remove(cacheName);
    }

    public static Set<String> ttlCacheNames() {
        return Set.copyOf(ttlCaches);
    }

    private static boolean isTtlCache(String cacheName) {
        return ttlCaches.contains(cacheName);
    }

    private static String expiryKey(String key) {
        return key + EXPIRY_KEY_SUFFIX;
    }

    private static String expiryValue(Duration ttl) {
        return String.valueOf(System.currentTimeMillis() + ttl.toMillis());
    }

    private static boolean isExpired(String expiry) {
        if (StringUtils.isBlank(expiry)) return false;
        try {
            return System.currentTimeMillis() >= Long.parseLong(expiry.trim());
        } catch (NumberFormatException e) {
            logger.debugf("Ignoring an invalid expiry time '%s'", expiry);
            return false;
        }
    }

    private static void logExpired(String cacheName) {
        logger.warnf("Cache '%s': a value saved with a TTL has expired and was removed", cacheName);
    }

    private static void requireTtl(Duration ttl, String cacheName) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) throw new IllegalArgumentException("ttl must be positive");
        if (!isTtlCache(cacheName)) {
            logger.warnf("Cache '%s' is not registered with registerTtlCache, so the TTL of its values is not checked", cacheName);
        }
    }

    // --- store access through the hot cache ---

    private static String read(String cacheName, String key) {
        String fresh = hot.getFresh(cacheName, key);
        if (fresh != null) return fresh;
        if (hot.isFreshAbsent(cacheName, key)) return null;
        if (!hot.isRegistered(cacheName)) return store().get(cacheName, key);

        long started = hot.now();
        String value = store().get(cacheName, key);
        hot.putLoaded(cacheName, key, value, started);
        return value;
    }

    /** {@code value == null} removes the key. */
    private static void write(String cacheName, String key, String value) {
        if (value == null) store().remove(cacheName, key);
        else store().put(cacheName, key, value);
        hot.put(cacheName, key, value);
    }

    private static Uni<String> readAsync(String cacheName, String key) {
        String fresh = hot.getFresh(cacheName, key);
        if (fresh != null) return Uni.createFrom().item(fresh);
        if (hot.isFreshAbsent(cacheName, key)) return Uni.createFrom().nullItem();
        if (!hot.isRegistered(cacheName)) return store().getAsync(cacheName, key);

        long started = hot.now();
        return store().getAsync(cacheName, key)
                .invoke(value -> hot.putLoaded(cacheName, key, value, started));
    }

    /** {@code value == null} removes the key. */
    private static Uni<Void> writeAsync(String cacheName, String key, String value) {
        Uni<Void> write = value == null ? store().removeAsync(cacheName, key) : store().putAsync(cacheName, key, value);
        return write.invoke(() -> hot.put(cacheName, key, value));
    }

    // --- blocking API ---

    public static void removeCache(String cacheName, String key) {
        requireKey(key);
        hot.maybeSweep();
        write(cacheName, key, null);
        if (isTtlCache(cacheName)) write(cacheName, expiryKey(key), null);
    }

    public static void saveCache(String cacheName, String key, String value) {
        requireKey(key);
        hot.maybeSweep();
        // the expiry goes first, so a reader never sees the new value with an old expiry
        if (isTtlCache(cacheName)) write(cacheName, expiryKey(key), null);
        write(cacheName, key, StringUtils.isBlank(value) ? null : value);
    }

    /**
     * Saves {@code value} so that it expires after {@code ttl}. The expiry is checked only in caches registered with
     * {@link #registerTtlCache(String)}. A blank value removes the key.
     */
    public static void saveCache(String cacheName, String key, String value, Duration ttl) {
        requireKey(key);
        if (StringUtils.isBlank(value)) {
            removeCache(cacheName, key);
            return;
        }
        requireTtl(ttl, cacheName);
        hot.maybeSweep();
        write(cacheName, expiryKey(key), expiryValue(ttl));
        write(cacheName, key, value);
    }

    public static String findCache(String cacheName, String key) {
        if (StringUtils.isBlank(key)) return null;
        hot.maybeSweep();
        String value = read(cacheName, key);
        if (value == null || !isTtlCache(cacheName)) return value;

        if (!isExpired(read(cacheName, expiryKey(key)))) return value;
        // the value goes first, so a reader never sees the value without its expiry
        write(cacheName, key, null);
        write(cacheName, expiryKey(key), null);
        logExpired(cacheName);
        return null;
    }

    // --- non-blocking API ---

    public static Uni<Void> removeCacheAsync(String cacheName, String key) {
        if (StringUtils.isBlank(key)) return Uni.createFrom().failure(keyRequired());
        hot.maybeSweep();
        Uni<Void> remove = writeAsync(cacheName, key, null);
        if (!isTtlCache(cacheName)) return remove;
        return remove.chain(() -> writeAsync(cacheName, expiryKey(key), null));
    }

    public static Uni<Void> saveCacheAsync(String cacheName, String key, String value) {
        if (StringUtils.isBlank(key)) return Uni.createFrom().failure(keyRequired());
        hot.maybeSweep();
        String stored = StringUtils.isBlank(value) ? null : value;
        if (!isTtlCache(cacheName)) return writeAsync(cacheName, key, stored);
        return writeAsync(cacheName, expiryKey(key), null)
                .chain(() -> writeAsync(cacheName, key, stored));
    }

    /** Non-blocking variant of {@link #saveCache(String, String, String, Duration)}. */
    public static Uni<Void> saveCacheAsync(String cacheName, String key, String value, Duration ttl) {
        if (StringUtils.isBlank(key)) return Uni.createFrom().failure(keyRequired());
        if (StringUtils.isBlank(value)) return removeCacheAsync(cacheName, key);
        try {
            requireTtl(ttl, cacheName);
        } catch (IllegalArgumentException e) {
            return Uni.createFrom().failure(e);
        }
        hot.maybeSweep();
        return writeAsync(cacheName, expiryKey(key), expiryValue(ttl))
                .chain(() -> writeAsync(cacheName, key, value));
    }

    public static Uni<String> findCacheAsync(String cacheName, String key) {
        if (StringUtils.isBlank(key)) return Uni.createFrom().nullItem();
        hot.maybeSweep();
        Uni<String> value = readAsync(cacheName, key);
        if (!isTtlCache(cacheName)) return value;

        return value.chain(found -> {
            if (found == null) return Uni.createFrom().nullItem();
            return readAsync(cacheName, expiryKey(key)).chain(expiry -> {
                if (!isExpired(expiry)) return Uni.createFrom().item(found);
                return writeAsync(cacheName, key, null)
                        .chain(() -> writeAsync(cacheName, expiryKey(key), null))
                        .invoke(() -> logExpired(cacheName))
                        .map(ignored -> (String) null);
            });
        });
    }

    private static void requireKey(String key) {
        if (StringUtils.isBlank(key)) throw keyRequired();
    }

    private static IllegalArgumentException keyRequired() {
        return new IllegalArgumentException("key can't be empty");
    }
}
