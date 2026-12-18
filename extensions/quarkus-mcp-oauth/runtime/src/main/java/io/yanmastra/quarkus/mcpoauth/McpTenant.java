package io.yanmastra.quarkus.mcpoauth;

/**
 * A tenant a user may connect an AI app to.
 *
 * @param id            the tenant's id, stored on the connection
 * @param name          shown on the consent page
 * @param accessEnabled whether agent access is switched on for this tenant; when off the consent page explains it
 */
public record McpTenant(String id, String name, boolean accessEnabled) {
}
