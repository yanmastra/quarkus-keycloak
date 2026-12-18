package io.yanmastra.quarkus.mcpoauth.security;

import io.quarkus.security.AuthenticationFailedException;

import java.util.Map;

/**
 * What to answer to an MCP request that is not let through.
 *
 * @param error OAuth error code; null when the request simply had no token
 */
record McpRefusal(int status, String error, String message) {

    static final McpRefusal NO_TOKEN = new McpRefusal(401, null, "Log in is required");

    AuthenticationFailedException toException() {
        return new AuthenticationFailedException(message, Map.of(McpRefusal.class.getName(), this));
    }

    static McpRefusal of(Throwable failure) {
        return failure instanceof AuthenticationFailedException e ? e.getAttribute(McpRefusal.class.getName()) : null;
    }
}
