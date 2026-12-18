package io.yanmastra.quarkus.mcpoauth;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

import java.time.Duration;
import java.util.Optional;

@ConfigRoot(phase = ConfigPhase.RUN_TIME)
@ConfigMapping(prefix = "mcp.oauth")
public interface McpOAuthConfig {

    /**
     * Switches agent access off for the whole application: the MCP endpoint and the OAuth endpoints answer 404.
     */
    @WithDefault("true")
    boolean enabled();

    /**
     * The one public address of the application, for example https://example.com. The documents and challenges sent
     * to AI apps use this address, never the host a request claims.
     */
    String baseUrl();

    /**
     * Names of the two scopes an AI app can ask for.
     */
    Scopes scopes();

    /**
     * Whether the application has tools that make changes. While false, only the read scope is offered, and the
     * consent page doesn't show "Make changes".
     */
    @WithDefault("false")
    boolean writeEnabled();

    /**
     * Start of every client id, access token and refresh token, followed by c_, a_ or r_. Lets secret scanners
     * recognise a leaked token.
     */
    @WithDefault("mcp")
    String tokenPrefix();

    /**
     * Name of the application, shown on the consent page.
     */
    @WithDefault("this application")
    String applicationName();

    /**
     * How long an access token works.
     */
    @WithDefault("PT1H")
    Duration accessTokenLifetime();

    /**
     * How long a refresh token works; each use gives a new one.
     */
    @WithDefault("P30D")
    Duration refreshTokenLifetime();

    /**
     * How long a connection lasts at most, refreshes included. After that the user connects again.
     */
    @WithDefault("P90D")
    Duration connectionLifetime();

    /**
     * How long an authorization code works.
     */
    @WithDefault("PT60S")
    Duration codeLifetime();

    /**
     * Key that signs the consent form, at least 32 characters. Without it a random key is made at start, so a
     * consent page opened before a restart must be reloaded. Set it when several instances serve the application.
     */
    Optional<String> signingKey();

    /**
     * Most requests allowed before answering 429.
     */
    RateLimits rateLimits();

    interface RateLimits {

        /** App registrations per client address and hour. */
        @WithDefault("20")
        int registerPerHour();

        /** Token and revocation requests per client address and minute. */
        @WithDefault("60")
        int tokenPerMinute();

        /** MCP requests per connection and minute. */
        @WithDefault("600")
        int mcpPerMinute();
    }

    interface Scopes {

        /**
         * Scope for reading, for example shop:read. Every connection has it.
         */
        String read();

        /**
         * Scope for making changes, for example shop:write.
         */
        String write();
    }
}
