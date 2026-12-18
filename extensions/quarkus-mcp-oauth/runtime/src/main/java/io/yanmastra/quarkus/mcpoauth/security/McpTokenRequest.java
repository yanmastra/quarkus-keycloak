package io.yanmastra.quarkus.mcpoauth.security;

import io.quarkus.security.identity.request.BaseAuthenticationRequest;

/**
 * A bearer token sent to the MCP endpoint. Its own type, so that no other identity provider sees these tokens.
 */
public class McpTokenRequest extends BaseAuthenticationRequest {

    final String token;

    McpTokenRequest(String token) {
        this.token = token;
    }
}
