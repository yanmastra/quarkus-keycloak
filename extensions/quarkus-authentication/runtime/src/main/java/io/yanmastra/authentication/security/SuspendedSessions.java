package io.yanmastra.authentication.security;

import io.smallrye.mutiny.Uni;
import io.yanmastra.quarkusBase.utils.KeyValueCacheUtils;
import org.apache.commons.lang3.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The login sessions of a user that must no longer be accepted, kept in the key/value cache. Tokens are not stored on
 * the server, so a logout or block is remembered here for as long as a token of that session could still be used.
 * <p>
 * The value of a user is a list of {@code sessionId|blockedAtEpochSeconds}. The session id {@link #ALL} blocks every
 * session that started (logged in) up to that moment; a later login is not affected.
 */
final class SuspendedSessions {

    static final String CACHE_NAME = "suspended-tokens";
    static final String KEY_PREFIX = "suspended_token_";
    static final String ALL = "*";

    static {
        // hot: read on every request, and almost always absent; TTL: entries are useless once the tokens expired
        KeyValueCacheUtils.registerHotCache(CACHE_NAME);
        KeyValueCacheUtils.registerTtlCache(CACHE_NAME);
    }

    private SuspendedSessions() {
    }

    static boolean isBlocked(String userId, String sessionId, Long authTime) {
        return matches(KeyValueCacheUtils.findCache(CACHE_NAME, key(userId)), sessionId, authTime);
    }

    static Uni<Boolean> isBlockedAsync(String userId, String sessionId, Long authTime) {
        return KeyValueCacheUtils.findCacheAsync(CACHE_NAME, key(userId))
                .map(list -> matches(list, sessionId, authTime));
    }

    static void block(String userId, String sessionId, Duration keep) {
        requireIds(userId, sessionId);
        String list = KeyValueCacheUtils.findCache(CACHE_NAME, key(userId));
        KeyValueCacheUtils.saveCache(CACHE_NAME, key(userId), add(list, sessionId, keep), keep);
    }

    static Uni<Void> blockAsync(String userId, String sessionId, Duration keep) {
        try {
            requireIds(userId, sessionId);
        } catch (IllegalArgumentException e) {
            return Uni.createFrom().failure(e);
        }
        return KeyValueCacheUtils.findCacheAsync(CACHE_NAME, key(userId))
                .chain(list -> KeyValueCacheUtils.saveCacheAsync(CACHE_NAME, key(userId), add(list, sessionId, keep), keep));
    }

    private static String key(String userId) {
        return KEY_PREFIX + userId;
    }

    private static void requireIds(String userId, String sessionId) {
        if (StringUtils.isBlank(userId)) throw new IllegalArgumentException("userId can't be empty");
        if (StringUtils.isBlank(sessionId)) throw new IllegalArgumentException("sessionId can't be empty");
    }

    static boolean matches(String list, String sessionId, Long authTime) {
        if (StringUtils.isBlank(list)) return false;
        for (String item : list.split(",")) {
            int separator = item.lastIndexOf('|');
            if (separator < 0) continue;
            String blocked = item.substring(0, separator);
            if (ALL.equals(blocked)) {
                if (authTime == null || authTime <= Long.parseLong(item.substring(separator + 1))) return true;
            } else if (blocked.equals(sessionId)) {
                return true;
            }
        }
        return false;
    }

    /** Adds {@code sessionId} and drops the entries older than {@code keep}. */
    static String add(String list, String sessionId, Duration keep) {
        long now = Instant.now().getEpochSecond();
        long oldest = now - keep.toSeconds();
        List<String> items = new ArrayList<>();
        if (StringUtils.isNotBlank(list)) {
            for (String item : list.split(",")) {
                int separator = item.lastIndexOf('|');
                if (separator < 0 || item.substring(0, separator).equals(sessionId)) continue;
                if (Long.parseLong(item.substring(separator + 1)) >= oldest) items.add(item);
            }
        }
        items.add(sessionId + '|' + now);
        return String.join(",", items);
    }
}
