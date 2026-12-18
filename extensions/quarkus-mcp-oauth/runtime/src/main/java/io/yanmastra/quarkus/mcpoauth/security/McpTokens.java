package io.yanmastra.quarkus.mcpoauth.security;

import io.yanmastra.quarkus.mcpoauth.McpConnection;
import io.yanmastra.quarkus.mcpoauth.McpOAuthConfig;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthConnection;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthToken;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Looks up tokens. They are random text without meaning, and the database only knows their hash.
 */
@ApplicationScoped
public class McpTokens {

    private static final Duration LAST_USED_PRECISION = Duration.ofMinutes(5);
    private static final SecureRandom RANDOM = new SecureRandom();

    @Inject
    EntityManager em;
    @Inject
    McpOAuthConfig config;

    /**
     * The connection an access token belongs to; empty when the token is unknown, expired or revoked, when its
     * connection is, or when it isn't an access token.
     */
    @Transactional
    public Optional<McpConnection> findConnection(String accessToken) {
        Instant now = Instant.now();
        Optional<McpOAuthToken> found = em.createQuery("""
                        select t from McpOAuthToken t join fetch t.connection c join fetch c.client
                        where t.tokenHash = :hash and t.type = :type and t.revokedAt is null and t.expiresAt > :now
                          and c.revokedAt is null and c.expiresAt > :now
                        """, McpOAuthToken.class)
                .setParameter("hash", hash(accessToken))
                .setParameter("type", McpOAuthToken.Type.ACCESS)
                .setParameter("now", now)
                .getResultStream().findFirst();
        if (found.isEmpty()) return Optional.empty();

        McpOAuthConnection connection = found.get().connection;
        if (!hasScope(found.get().scope, config.scopes().read())) return Optional.empty();
        if (connection.lastUsedAt == null || connection.lastUsedAt.isBefore(now.minus(LAST_USED_PRECISION))) {
            em.createQuery("update McpOAuthConnection c set c.lastUsedAt = :now where c.id = :id")
                    .setParameter("now", now).setParameter("id", connection.id).executeUpdate();
        }

        boolean write = hasScope(found.get().scope, config.scopes().write()) && hasScope(connection.scope, config.scopes().write());
        return Optional.of(new McpConnection(connection.id, connection.tenantId, connection.userId,
                connection.client.clientId, connection.client.name, write));
    }

    /** A new random value of 256 bits, for example a token or a code. */
    public static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** A new value with the configured prefix; kind is c (client id), a (access), r (refresh) or s (secret). */
    public String newValue(String kind) {
        return config.tokenPrefix() + kind + "_" + random();
    }

    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean hasScope(String scopes, String scope) {
        return Arrays.asList(scopes.split(" ")).contains(scope);
    }
}
