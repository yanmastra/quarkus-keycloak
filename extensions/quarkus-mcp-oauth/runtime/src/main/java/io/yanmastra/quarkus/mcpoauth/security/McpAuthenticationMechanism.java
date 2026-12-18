package io.yanmastra.quarkus.mcpoauth.security;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.yanmastra.quarkus.mcpoauth.McpOAuthConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Set;

/**
 * Login for the MCP endpoint: a bearer token in the Authorization header, and nothing else. Cookies and the
 * application's own web tokens don't count here, and an agent's token doesn't count anywhere else.
 * <p>
 * It runs before the web login and always decides about an MCP request, so the web login never sees one and can't
 * answer it with a redirect to the login page.
 */
@ApplicationScoped
public class McpAuthenticationMechanism implements HttpAuthenticationMechanism {

    private static final String REFUSAL = McpRefusal.class.getName();

    @Inject
    McpPaths paths;
    @Inject
    McpOAuthConfig config;

    @Override
    public int getPriority() {
        return DEFAULT_PRIORITY + 1000;
    }

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext context, IdentityProviderManager identityProviderManager) {
        if (paths.isOAuthApi(context)) {
            // Apps call these without cookies; a Basic header here is an app's secret, not a web login.
            return Uni.createFrom().item(QuarkusSecurityIdentity.builder().setAnonymous(true).build());
        }
        if (!paths.isMcp(context)) return Uni.createFrom().nullItem();

        context.put(HttpAuthenticationMechanism.class.getName(), this);
        if (!config.enabled()) return refuse(context, new McpRefusal(404, "not_found", "Agent access is not available"));

        String token = bearerToken(context);
        if (token == null) return refuse(context, McpRefusal.NO_TOKEN);

        return identityProviderManager.authenticate(new McpTokenRequest(token))
                .onFailure().invoke(e -> context.put(REFUSAL, McpRefusal.of(e)));
    }

    private static Uni<SecurityIdentity> refuse(RoutingContext context, McpRefusal refusal) {
        context.put(REFUSAL, refusal);
        return Uni.createFrom().failure(refusal.toException());
    }

    private static String bearerToken(RoutingContext context) {
        String header = context.request().getHeader(HttpHeaderNames.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return null;
        String token = header.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext context) {
        McpRefusal refusal = refusal(context);
        if (refusal == null) return Uni.createFrom().nullItem();
        return Uni.createFrom().item(refusal.status() == 401
                ? new ChallengeData(401, HttpHeaderNames.WWW_AUTHENTICATE, wwwAuthenticate(refusal))
                : new ChallengeData(refusal.status()));
    }

    /**
     * Ends the response here, so that no error page of the application replaces it.
     */
    @Override
    public Uni<Boolean> sendChallenge(RoutingContext context) {
        McpRefusal refusal = refusal(context);
        if (refusal == null) return Uni.createFrom().item(false);

        HttpServerResponse response = context.response().setStatusCode(refusal.status());
        response.putHeader(HttpHeaderNames.CACHE_CONTROL, "no-store");
        if (refusal.status() == 401) response.putHeader(HttpHeaderNames.WWW_AUTHENTICATE, wwwAuthenticate(refusal));
        if (refusal.error() == null) {
            response.end();
        } else {
            response.putHeader(HttpHeaderNames.CONTENT_TYPE, "application/json");
            response.end(new JsonObject().put("error", refusal.error()).put("error_description", refusal.message()).encode());
        }
        return Uni.createFrom().item(true);
    }

    /** Null for the rest of the application, where the web login answers. */
    private McpRefusal refusal(RoutingContext context) {
        McpRefusal refusal = context.get(REFUSAL);
        return refusal == null && paths.isMcp(context) ? McpRefusal.NO_TOKEN : refusal;
    }

    private String wwwAuthenticate(McpRefusal refusal) {
        String baseUrl = config.baseUrl().endsWith("/") ? config.baseUrl().substring(0, config.baseUrl().length() - 1) : config.baseUrl();
        String header = "Bearer resource_metadata=\"" + baseUrl + "/.well-known/oauth-protected-resource\", scope=\"" + config.scopes().read() + (config.writeEnabled() ? " " + config.scopes().write() : "") + "\"";
        return refusal.error() == null ? header : header + ", error=\"" + refusal.error() + "\", error_description=\"" + refusal.message() + "\"";
    }

    @Override
    public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
        return Set.of(McpTokenRequest.class);
    }
}
