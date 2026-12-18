package io.yanmastra.quarkus.mcpoauth;

import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthConnection;
import io.yanmastra.quarkus.mcpoauth.oauth.McpOAuthStore;
import io.yanmastra.quarkus.mcpoauth.security.McpTokens;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

import java.net.URI;
import java.time.Instant;
import java.util.List;

/** For the application's "connected apps" page: the apps connected to a tenant, and disconnecting them. */
@ApplicationScoped
public class McpConnections {

    @Inject
    EntityManager em;
    @Inject
    McpOAuthStore store;
    @Inject
    McpOAuthConfig config;

    /** Connections of this tenant that still work, newest first. */
    @Transactional
    public List<McpConnectionInfo> list(String tenantId) {
        return em.createQuery("""
                        select c from McpOAuthConnection c join fetch c.client
                        where c.tenantId = :tenant and c.revokedAt is null and c.expiresAt > :now
                        order by c.createdAt desc, c.id""", McpOAuthConnection.class)
                .setParameter("tenant", tenantId).setParameter("now", Instant.now())
                .getResultStream().map(this::info).toList();
    }

    /**
     * Ends a connection of this tenant and all its tokens. False when there is no such connection in this tenant,
     * or it had already ended.
     *
     * @param by who ended it, kept on the connection
     */
    @Transactional
    public boolean revoke(String tenantId, String connectionId, String by) {
        Long found = em.createQuery("select count(c) from McpOAuthConnection c where c.id = :id and c.tenantId = :tenant", Long.class)
                .setParameter("id", connectionId).setParameter("tenant", tenantId).getSingleResult();
        return found > 0 && store.revoke(connectionId, by);
    }

    private McpConnectionInfo info(McpOAuthConnection c) {
        String host;
        try {
            host = URI.create(c.client.redirectUris.split("\n")[0]).getHost();
        } catch (IllegalArgumentException e) {
            host = null;
        }
        return new McpConnectionInfo(c.id, c.tenantId, c.userId, c.client.name, host,
                McpTokens.hasScope(c.scope, config.scopes().write()), c.createdAt, c.lastUsedAt, c.expiresAt);
    }
}
