package io.yanmastra.quarkus.mcpoauth.oauth;

import io.yanmastra.quarkus.mcpoauth.McpAccess;
import io.yanmastra.quarkus.mcpoauth.McpAccessProvider;
import io.yanmastra.quarkus.mcpoauth.McpConnection;
import io.yanmastra.quarkus.mcpoauth.McpOAuthConfig;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthClient;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthCode;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthConnection;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthToken;
import io.yanmastra.quarkus.mcpoauth.security.McpTokens;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * All database work of the OAuth endpoints. Every method is one transaction, and answers with a result instead of an
 * exception, so that a connection revoked because a code or refresh token was used twice stays revoked although the
 * request is answered with an error.
 */
@ApplicationScoped
public class McpOAuthStore {

    private static final Logger log = Logger.getLogger(McpOAuthStore.class);

    @Inject
    EntityManager em;
    @Inject
    McpOAuthConfig config;
    @Inject
    McpTokens tokens;
    @Inject
    McpAccessProvider accessProvider;

    /** Tokens handed to an app. */
    public record Issued(String accessToken, String refreshToken, long expiresIn, String scope) {
    }

    /** Either tokens, or the OAuth error to answer with. */
    public record Grant(Issued issued, String error, String description) {
        static Grant ok(Issued issued) {
            return new Grant(issued, null, null);
        }

        static Grant fail(String error, String description) {
            return new Grant(null, error, description);
        }
    }

    // ---------------------------------------------------------------- clients

    @Transactional
    public Optional<McpOAuthClient> findClient(String clientId) {
        return em.createQuery("select c from McpOAuthClient c where c.clientId = :id", McpOAuthClient.class)
                .setParameter("id", clientId).getResultStream().findFirst();
    }

    @Transactional
    public void saveClient(McpOAuthClient client) {
        em.persist(client);
    }

    /** Stores or refreshes an app described by its metadata document. */
    @Transactional
    public McpOAuthClient saveMetadataClient(McpClientRegistry.Metadata metadata) {
        McpOAuthClient client = findClient(metadata.clientId()).orElseGet(McpOAuthClient::new);
        boolean isNew = client.clientId == null;
        client.clientId = metadata.clientId();
        client.metadataUrl = metadata.clientId();
        client.name = metadata.name();
        client.clientUri = metadata.clientUri();
        client.redirectUris = String.join("\n", metadata.redirectUris());
        client.authMethod = "none";
        client.metadataFetchedAt = Instant.now();
        if (isNew) em.persist(client);
        return client;
    }

    // ---------------------------------------------------------------- consent

    /** Records the user's permission, and returns the authorization code for it. */
    @Transactional
    public String connect(String clientId, String tenantId, String userId, String scope, String redirectUri, String codeChallenge) {
        Instant now = Instant.now();
        McpOAuthClient client = findClient(clientId).orElseThrow();

        McpOAuthConnection connection = new McpOAuthConnection();
        connection.client = client;
        connection.tenantId = tenantId;
        connection.userId = userId;
        connection.scope = scope;
        connection.expiresAt = now.plus(config.connectionLifetime());
        em.persist(connection);

        String code = McpTokens.random();
        McpOAuthCode row = new McpOAuthCode();
        row.codeHash = McpTokens.hash(code);
        row.connection = connection;
        row.redirectUri = redirectUri;
        row.codeChallenge = codeChallenge;
        row.expiresAt = now.plus(config.codeLifetime());
        em.persist(row);
        log.infof("App %s connected to tenant %s by user %s (connection %s)", client.name, tenantId, userId, connection.id);
        return code;
    }

    // ---------------------------------------------------------------- token endpoint

    @Transactional
    public Grant exchangeCode(McpOAuthClient client, String code, String redirectUri, String codeVerifier) {
        Instant now = Instant.now();
        McpOAuthCode row = em.createQuery("""
                        select c from McpOAuthCode c join fetch c.connection n join fetch n.client
                        where c.codeHash = :hash""", McpOAuthCode.class)
                .setParameter("hash", McpTokens.hash(code)).getResultStream().findFirst().orElse(null);
        if (row == null) return Grant.fail("invalid_grant", "Unknown authorization code");

        McpOAuthConnection connection = row.connection;
        if (!connection.client.id.equals(client.id)) return Grant.fail("invalid_grant", "The code was issued to another app");
        if (!row.redirectUri.equals(redirectUri)) return Grant.fail("invalid_grant", "redirect_uri differs from the authorization request");
        if (!McpPkce.matches(codeVerifier, row.codeChallenge)) return Grant.fail("invalid_grant", "code_verifier does not match");

        // One conditional update: of two simultaneous requests, only one wins.
        int won = em.createQuery("update McpOAuthCode c set c.usedAt = :now where c.id = :id and c.usedAt is null and c.expiresAt > :now")
                .setParameter("now", now).setParameter("id", row.id).executeUpdate();
        if (won == 0) {
            if (row.usedAt != null || usedSince(row)) {
                revoke(connection.id, "reused-code");
                log.warnf("Authorization code of connection %s was used twice; the connection is revoked", connection.id);
            }
            return Grant.fail("invalid_grant", "The authorization code was already used or has expired");
        }
        if (connection.revokedAt != null) return Grant.fail("invalid_grant", "The connection was ended");

        String denied = denied(connection);
        if (denied != null) return Grant.fail("invalid_grant", denied);
        return Grant.ok(issue(connection, connection.scope, now));
    }

    private boolean usedSince(McpOAuthCode row) {
        Instant usedAt = em.createQuery("select c.usedAt from McpOAuthCode c where c.id = :id", Instant.class)
                .setParameter("id", row.id).getSingleResult();
        return usedAt != null;
    }

    @Transactional
    public Grant refresh(McpOAuthClient client, String refreshToken, String requestedScope) {
        Instant now = Instant.now();
        McpOAuthToken token = em.createQuery("""
                        select t from McpOAuthToken t join fetch t.connection n join fetch n.client
                        where t.tokenHash = :hash and t.type = :type""", McpOAuthToken.class)
                .setParameter("hash", McpTokens.hash(refreshToken)).setParameter("type", McpOAuthToken.Type.REFRESH)
                .getResultStream().findFirst().orElse(null);
        if (token == null) return Grant.fail("invalid_grant", "Unknown refresh token");

        McpOAuthConnection connection = token.connection;
        if (!connection.client.id.equals(client.id)) return Grant.fail("invalid_grant", "The token was issued to another app");
        if (connection.revokedAt != null || !connection.expiresAt.isAfter(now)) {
            return Grant.fail("invalid_grant", "The connection has ended; connect the app again");
        }
        if (token.revokedAt != null || !token.expiresAt.isAfter(now)) return Grant.fail("invalid_grant", "The refresh token has expired");

        String scope = token.scope;
        if (requestedScope != null && !requestedScope.isBlank()) {
            Set<String> granted = scopes(token.scope);
            Set<String> requested = scopes(requestedScope);
            if (!granted.containsAll(requested)) return Grant.fail("invalid_scope", "A refresh can't add scopes");
            scope = String.join(" ", requested);
            if (!McpTokens.hasScope(scope, config.scopes().read())) return Grant.fail("invalid_scope", "The read scope is required");
        }

        // Checked before the token is used up: an app whose access is switched off keeps its connection.
        String denied = denied(connection);
        if (denied != null) return Grant.fail("invalid_grant", denied);

        int won = em.createQuery("update McpOAuthToken t set t.usedAt = :now where t.id = :id and t.usedAt is null")
                .setParameter("now", now).setParameter("id", token.id).executeUpdate();
        if (won == 0) {
            revoke(connection.id, "reused-refresh-token");
            log.warnf("Refresh token of connection %s was used twice; the connection is revoked", connection.id);
            return Grant.fail("invalid_grant", "The refresh token was already used; connect the app again");
        }
        return Grant.ok(issue(connection, scope, now));
    }

    private String denied(McpOAuthConnection connection) {
        McpAccess access = accessProvider.resolve(new McpConnection(connection.id, connection.tenantId, connection.userId,
                connection.client.clientId, connection.client.name, McpTokens.hasScope(connection.scope, config.scopes().write())));
        if (access instanceof McpAccess.Allowed) return null;
        return access instanceof McpAccess.Denied d ? d.reason() : "Agent access is not allowed";
    }

    private Issued issue(McpOAuthConnection connection, String scope, Instant now) {
        String access = tokens.newValue("a");
        String refresh = tokens.newValue("r");
        Instant accessEnd = earliest(now.plus(config.accessTokenLifetime()), connection.expiresAt);
        em.persist(token(connection, access, McpOAuthToken.Type.ACCESS, scope, accessEnd));
        em.persist(token(connection, refresh, McpOAuthToken.Type.REFRESH, scope, earliest(now.plus(config.refreshTokenLifetime()), connection.expiresAt)));
        return new Issued(access, refresh, Math.max(1, Duration.between(now, accessEnd).toSeconds()), scope);
    }

    private static McpOAuthToken token(McpOAuthConnection connection, String value, McpOAuthToken.Type type, String scope, Instant expiresAt) {
        McpOAuthToken token = new McpOAuthToken();
        token.connection = connection;
        token.tokenHash = McpTokens.hash(value);
        token.type = type;
        token.scope = scope;
        token.expiresAt = expiresAt;
        return token;
    }

    /**
     * RFC 7009: a refresh token ends the connection, an access token only itself. Unknown tokens and other apps'
     * tokens change nothing.
     */
    @Transactional
    public void revokeToken(McpOAuthClient client, String value) {
        McpOAuthToken token = em.createQuery("select t from McpOAuthToken t join fetch t.connection n join fetch n.client where t.tokenHash = :hash", McpOAuthToken.class)
                .setParameter("hash", McpTokens.hash(value)).getResultStream().findFirst().orElse(null);
        if (token == null || !token.connection.client.id.equals(client.id)) return;
        if (token.type == McpOAuthToken.Type.REFRESH) {
            revoke(token.connection.id, "app");
        } else if (token.revokedAt == null) {
            token.revokedAt = Instant.now();
        }
    }

    /** Ends a connection and all its tokens. False when it had already ended. */
    @Transactional
    public boolean revoke(String connectionId, String by) {
        Instant now = Instant.now();
        int ended = em.createQuery("update McpOAuthConnection c set c.revokedAt = :now, c.revokedBy = :by where c.id = :id and c.revokedAt is null")
                .setParameter("now", now).setParameter("by", by).setParameter("id", connectionId).executeUpdate();
        em.createQuery("update McpOAuthToken t set t.revokedAt = :now where t.connection.id = :id and t.revokedAt is null")
                .setParameter("now", now).setParameter("id", connectionId).executeUpdate();
        return ended > 0;
    }

    // ---------------------------------------------------------------- cleanup

    /** Deletes what can never be used again. Connections stay, so logs stay readable. */
    @Transactional
    public int cleanup() {
        Instant now = Instant.now();
        Instant dayAgo = now.minus(Duration.ofDays(1));
        int codes = em.createQuery("delete from McpOAuthCode c where c.expiresAt < :t").setParameter("t", dayAgo).executeUpdate();
        int tokens = em.createQuery("delete from McpOAuthToken t where t.expiresAt < :t").setParameter("t", dayAgo).executeUpdate();
        int clients = em.createQuery("""
                        delete from McpOAuthClient c where c.createdAt < :t
                          and not exists (select 1 from McpOAuthConnection n where n.client = c)""")
                .setParameter("t", now.minus(Duration.ofDays(30))).executeUpdate();
        return codes + tokens + clients;
    }

    static Set<String> scopes(String scope) {
        return new LinkedHashSet<>(Arrays.asList(scope.trim().split("\\s+")));
    }

    private static Instant earliest(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }
}
