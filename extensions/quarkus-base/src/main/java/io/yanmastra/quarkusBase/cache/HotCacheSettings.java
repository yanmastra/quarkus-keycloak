package io.yanmastra.quarkusBase.cache;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * Global settings of the in-memory hot cache in front of {@link io.yanmastra.quarkusBase.utils.KeyValueCacheUtils}.
 * They apply to every registered hot cache.
 *
 * @param idleTtl          an entry not read or written for this long is removed from memory (it stays in the store)
 * @param checkInterval    an entry older than this is read from the store again before it is returned, so a change
 *                         made by another instance is seen after at most this long
 * @param maxBytesPerCache memory limit of each registered hot cache; when exceeded, the least recently used entries
 *                         are removed from memory
 * @param sweepPeriod      idle entries are looked for at most this often, during normal cache calls
 */
public record HotCacheSettings(Duration idleTtl, Duration checkInterval, long maxBytesPerCache, Duration sweepPeriod) {
    private static final Logger logger = Logger.getLogger(HotCacheSettings.class.getName());

    public static final String IDLE_TTL_PROPERTY = "kvcache.hot.idle-ttl";
    public static final String CHECK_INTERVAL_PROPERTY = "kvcache.hot.check-interval";
    public static final String MAX_SIZE_PROPERTY = "kvcache.hot.max-size";

    public static final Duration DEFAULT_IDLE_TTL = Duration.ofMinutes(10);
    public static final Duration DEFAULT_CHECK_INTERVAL = Duration.ofMinutes(1);
    public static final long DEFAULT_MAX_BYTES_PER_CACHE = 20L * 1024 * 1024;
    public static final Duration DEFAULT_SWEEP_PERIOD = Duration.ofMinutes(1);

    public HotCacheSettings {
        Objects.requireNonNull(idleTtl, "idleTtl");
        Objects.requireNonNull(checkInterval, "checkInterval");
        Objects.requireNonNull(sweepPeriod, "sweepPeriod");
        if (idleTtl.isNegative() || idleTtl.isZero()) throw new IllegalArgumentException("idleTtl must be positive");
        if (checkInterval.isNegative()) throw new IllegalArgumentException("checkInterval can't be negative");
        if (maxBytesPerCache <= 0) throw new IllegalArgumentException("maxBytesPerCache must be positive");
        if (sweepPeriod.isNegative()) throw new IllegalArgumentException("sweepPeriod can't be negative");
    }

    public static HotCacheSettings defaults() {
        return new HotCacheSettings(DEFAULT_IDLE_TTL, DEFAULT_CHECK_INTERVAL, DEFAULT_MAX_BYTES_PER_CACHE, DEFAULT_SWEEP_PERIOD);
    }

    /**
     * Reads {@value #IDLE_TTL_PROPERTY}, {@value #CHECK_INTERVAL_PROPERTY} and {@value #MAX_SIZE_PROPERTY}; a missing
     * or invalid value falls back to its default (an invalid one is logged).
     */
    public static HotCacheSettings fromConfig() {
        return new HotCacheSettings(
                configValue(IDLE_TTL_PROPERTY, DEFAULT_IDLE_TTL, HotCacheSettings::parseDuration),
                configValue(CHECK_INTERVAL_PROPERTY, DEFAULT_CHECK_INTERVAL, HotCacheSettings::parseDuration),
                configValue(MAX_SIZE_PROPERTY, DEFAULT_MAX_BYTES_PER_CACHE, HotCacheSettings::parseSize),
                DEFAULT_SWEEP_PERIOD);
    }

    private interface Parser<T> {
        T parse(String value);
    }

    private static <T> T configValue(String property, T defaultValue, Parser<T> parser) {
        String raw = null;
        try {
            raw = ConfigProvider.getConfig().getConfigValue(property).getValue();
        } catch (Exception e) {
            logger.debugf("Could not read %s: %s", property, e.getMessage());
        }
        if (StringUtils.isBlank(raw)) return defaultValue;
        try {
            return parser.parse(raw.trim());
        } catch (RuntimeException e) {
            logger.warnf("Invalid value '%s' for %s, using the default %s", raw, property, defaultValue);
            return defaultValue;
        }
    }

    /** Accepts {@code 500ms}, {@code 30s}, {@code 10m}, {@code 2h}, {@code 1d}, a plain number of seconds, or ISO-8601 ({@code PT10M}). */
    static Duration parseDuration(String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.startsWith("p")) return Duration.parse(value.trim().toUpperCase(Locale.ROOT));
        if (v.endsWith("ms")) return Duration.ofMillis(Long.parseLong(v.substring(0, v.length() - 2).trim()));
        char unit = v.charAt(v.length() - 1);
        if (Character.isDigit(unit)) return Duration.ofSeconds(Long.parseLong(v));
        long amount = Long.parseLong(v.substring(0, v.length() - 1).trim());
        return switch (unit) {
            case 's' -> Duration.ofSeconds(amount);
            case 'm' -> Duration.ofMinutes(amount);
            case 'h' -> Duration.ofHours(amount);
            case 'd' -> Duration.ofDays(amount);
            default -> throw new IllegalArgumentException("Unknown duration unit in " + value);
        };
    }

    /** Accepts a plain number of bytes or a number followed by {@code B}, {@code KB}, {@code MB} or {@code GB} (1 KB = 1024 bytes). */
    static long parseSize(String value) {
        String v = value.trim().toUpperCase(Locale.ROOT);
        long multiplier = 1;
        if (v.endsWith("KB")) multiplier = 1024L;
        else if (v.endsWith("MB")) multiplier = 1024L * 1024;
        else if (v.endsWith("GB")) multiplier = 1024L * 1024 * 1024;
        String number = v.replaceAll("[KMG]?B$", "").trim();
        return Long.parseLong(number) * multiplier;
    }
}
