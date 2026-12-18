package io.yanmastra.quarkus.mcpoauth.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.UUID;

/**
 * An access or refresh token. Only its hash is stored. A used refresh token stays until it expires, because
 * detecting that it is used again needs it.
 */
@Entity
@Table(name = "mcp_oauth_token",
        uniqueConstraints = @UniqueConstraint(name = "uk_mcp_oauth_token_token_hash", columnNames = "token_hash"),
        indexes = {
                @Index(name = "ix_mcp_oauth_token_connection_id", columnList = "connection_id"),
                @Index(name = "ix_mcp_oauth_token_expires_at", columnList = "expires_at")
        })
public class McpOAuthToken {

    public enum Type { ACCESS, REFRESH }

    @Id
    @Column(name = "id", length = 36, nullable = false)
    public String id = UUID.randomUUID().toString();

    @Column(name = "token_hash", length = 64, nullable = false)
    public String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", length = 16, nullable = false)
    public Type type;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "connection_id", nullable = false, foreignKey = @ForeignKey(name = "fk_mcp_oauth_token_connection"))
    public McpOAuthConnection connection;

    /** Never more than the connection's scope; separated by spaces. */
    @Column(name = "scope", length = 255, nullable = false)
    public String scope;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt = Instant.now();

    @Column(name = "expires_at", nullable = false)
    public Instant expiresAt;

    @Column(name = "used_at")
    public Instant usedAt;

    @Column(name = "revoked_at")
    public Instant revokedAt;
}
