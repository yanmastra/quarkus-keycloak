package io.yanmastra.quarkus.mcpoauth;

import io.quarkus.security.identity.SecurityIdentity;

import java.util.Optional;

/**
 * One AI app connected by one user to one tenant.
 *
 * @param write whether the token of this request may make changes; reading is always allowed
 */
public record McpConnection(String id, String tenantId, String userId, String clientId, String clientName, boolean write) {

    public static final String IDENTITY_ATTRIBUTE = "io.yanmastra.quarkus.mcpoauth.connection";

    /**
     * The connection behind the current request; empty when the request did not come from an AI app.
     */
    public static Optional<McpConnection> of(SecurityIdentity identity) {
        return Optional.ofNullable(identity.<McpConnection>getAttribute(IDENTITY_ATTRIBUTE));
    }
}
