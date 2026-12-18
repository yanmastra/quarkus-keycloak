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
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.UUID;

/**
 * An authorization code: lives one minute and is exchanged for tokens once. Only its hash is stored.
 */
@Entity
@Table(name = "mcp_oauth_code",
        uniqueConstraints = @UniqueConstraint(name = "uk_mcp_oauth_code_code_hash", columnNames = "code_hash"),
        indexes = {
                @Index(name = "ix_mcp_oauth_code_connection_id", columnList = "connection_id"),
                @Index(name = "ix_mcp_oauth_code_expires_at", columnList = "expires_at")
        })
public class McpOAuthCode {

    @Id
    @Column(name = "id", length = 36, nullable = false)
    public String id = UUID.randomUUID().toString();

    @Column(name = "code_hash", length = 64, nullable = false)
    public String codeHash;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "connection_id", nullable = false, foreignKey = @ForeignKey(name = "fk_mcp_oauth_code_connection"))
    public McpOAuthConnection connection;

    @Column(name = "redirect_uri", length = 2048, nullable = false)
    public String redirectUri;

    @Column(name = "code_challenge", length = 128, nullable = false)
    public String codeChallenge;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt = Instant.now();

    @Column(name = "expires_at", nullable = false)
    public Instant expiresAt;

    @Column(name = "used_at")
    public Instant usedAt;
}
