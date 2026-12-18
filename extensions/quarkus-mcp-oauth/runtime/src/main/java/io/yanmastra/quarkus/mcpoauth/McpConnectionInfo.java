package io.yanmastra.quarkus.mcpoauth;

import java.time.Instant;

/**
 * A connection as shown on the application's "connected apps" page.
 *
 * @param appHost host that receives the access, taken from the app's redirect address
 * @param write   whether the user allowed changes
 */
public record McpConnectionInfo(String id, String tenantId, String userId, String appName, String appHost, boolean write,
                                Instant connectedAt, Instant lastUsedAt, Instant expiresAt) {
}
