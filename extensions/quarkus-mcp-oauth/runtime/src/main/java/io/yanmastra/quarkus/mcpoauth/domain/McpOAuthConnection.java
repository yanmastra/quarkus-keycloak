package io.yanmastra.quarkus.mcpoauth.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One user's permission for one app to act in one tenant. Revoked rather than deleted, so logs stay readable.
 * The tenant and user belong to the application, so they are plain text without a foreign key.
 */
@Entity
@Table(name = "mcp_oauth_connection", indexes = {
        @Index(name = "ix_mcp_oauth_connection_tenant_id", columnList = "tenant_id"),
        @Index(name = "ix_mcp_oauth_connection_user_id", columnList = "user_id"),
        @Index(name = "ix_mcp_oauth_connection_client_id", columnList = "client_id")
})
public class McpOAuthConnection {

    @Id
    @Column(name = "id", length = 36, nullable = false)
    public String id = UUID.randomUUID().toString();

    @Column(name = "tenant_id", length = 255, nullable = false)
    public String tenantId;

    @Column(name = "user_id", length = 255, nullable = false)
    public String userId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "client_id", nullable = false, foreignKey = @ForeignKey(name = "fk_mcp_oauth_connection_client"))
    public McpOAuthClient client;

    /** Scopes the user allowed, separated by spaces. */
    @Column(name = "scope", length = 255, nullable = false)
    public String scope;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt = Instant.now();

    /** Written at most once every few minutes. */
    @Column(name = "last_used_at")
    public Instant lastUsedAt;

    @Column(name = "expires_at", nullable = false)
    public Instant expiresAt;

    @Column(name = "revoked_at")
    public Instant revokedAt;

    @Column(name = "revoked_by", length = 255)
    public String revokedBy;
}
