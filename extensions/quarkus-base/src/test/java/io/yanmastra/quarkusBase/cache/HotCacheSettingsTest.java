package io.yanmastra.quarkusBase.cache;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class HotCacheSettingsTest {

    @Test
    void defaults() {
        HotCacheSettings settings = HotCacheSettings.defaults();
        assertEquals(Duration.ofMinutes(10), settings.idleTtl());
        assertEquals(Duration.ofMinutes(1), settings.checkInterval());
        assertEquals(20L * 1024 * 1024, settings.maxBytesPerCache());
        assertEquals(Duration.ofMinutes(1), settings.sweepPeriod());
    }

    @Test
    void parsesDurations() {
        assertEquals(Duration.ofMillis(500), HotCacheSettings.parseDuration("500ms"));
        assertEquals(Duration.ofSeconds(30), HotCacheSettings.parseDuration("30s"));
        assertEquals(Duration.ofSeconds(45), HotCacheSettings.parseDuration("45"));
        assertEquals(Duration.ofMinutes(10), HotCacheSettings.parseDuration("10m"));
        assertEquals(Duration.ofHours(2), HotCacheSettings.parseDuration("2H"));
        assertEquals(Duration.ofDays(1), HotCacheSettings.parseDuration("1d"));
        assertEquals(Duration.ofMinutes(10), HotCacheSettings.parseDuration("PT10M"));
        assertThrows(RuntimeException.class, () -> HotCacheSettings.parseDuration("10x"));
    }

    @Test
    void parsesSizes() {
        assertEquals(1000, HotCacheSettings.parseSize("1000"));
        assertEquals(512, HotCacheSettings.parseSize("512B"));
        assertEquals(64 * 1024, HotCacheSettings.parseSize("64KB"));
        assertEquals(20L * 1024 * 1024, HotCacheSettings.parseSize("20MB"));
        assertEquals(20L * 1024 * 1024, HotCacheSettings.parseSize("20 mb"));
        assertEquals(1024L * 1024 * 1024, HotCacheSettings.parseSize("1GB"));
        assertThrows(RuntimeException.class, () -> HotCacheSettings.parseSize("many"));
    }

    @Test
    void rejectsInvalidSettings() {
        assertThrows(IllegalArgumentException.class,
                () -> new HotCacheSettings(Duration.ZERO, Duration.ofMinutes(1), 1, Duration.ofMinutes(1)));
        assertThrows(IllegalArgumentException.class,
                () -> new HotCacheSettings(Duration.ofMinutes(1), Duration.ofMinutes(1), 0, Duration.ofMinutes(1)));
        assertThrows(IllegalArgumentException.class,
                () -> new HotCacheSettings(Duration.ofMinutes(1), Duration.ofSeconds(-1), 1, Duration.ofMinutes(1)));
    }

    @Test
    void fromConfigReadsProperties() {
        System.setProperty(HotCacheSettings.IDLE_TTL_PROPERTY, "5m");
        System.setProperty(HotCacheSettings.CHECK_INTERVAL_PROPERTY, "30s");
        System.setProperty(HotCacheSettings.MAX_SIZE_PROPERTY, "not-a-size");
        try {
            HotCacheSettings settings = HotCacheSettings.fromConfig();
            assertEquals(Duration.ofMinutes(5), settings.idleTtl());
            assertEquals(Duration.ofSeconds(30), settings.checkInterval());
            assertEquals(HotCacheSettings.DEFAULT_MAX_BYTES_PER_CACHE, settings.maxBytesPerCache(), "invalid value falls back");
        } finally {
            System.clearProperty(HotCacheSettings.IDLE_TTL_PROPERTY);
            System.clearProperty(HotCacheSettings.CHECK_INTERVAL_PROPERTY);
            System.clearProperty(HotCacheSettings.MAX_SIZE_PROPERTY);
        }
    }
}
