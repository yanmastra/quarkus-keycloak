package io.yanmastra.quarkus.mcpoauth.security;

import io.quarkus.security.credential.TokenCredential;
import io.quarkus.security.identity.AuthenticationRequestContext;
import io.quarkus.security.identity.IdentityProvider;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.smallrye.mutiny.Uni;
import io.yanmastra.authentication.security.UserPrincipal;
import io.yanmastra.quarkus.mcpoauth.McpAccess;
import io.yanmastra.quarkus.mcpoauth.McpAccessProvider;
import io.yanmastra.quarkus.mcpoauth.McpConnection;
import io.yanmastra.quarkus.mcpoauth.oauth.McpRateLimiter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.json.Json;
import org.eclipse.microprofile.jwt.Claims;
import org.jboss.logging.Logger;
import org.jose4j.jwt.JwtClaims;

import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Turns an agent's token into the same kind of identity a web login gives, so the application's services work
 * unchanged. The tenant always comes from the connection.
 */
@ApplicationScoped
public class McpIdentityProvider implements IdentityProvider<McpTokenRequest> {

    private static final Logger log = Logger.getLogger(McpIdentityProvider.class);

    @Inject
    McpTokens tokens;
    @Inject
    McpAccessProvider accessProvider;
    @Inject
    McpRateLimiter limiter;

    @Override
    public Class<McpTokenRequest> getRequestType() {
        return McpTokenRequest.class;
    }

    @Override
    public Uni<SecurityIdentity> authenticate(McpTokenRequest request, AuthenticationRequestContext context) {
        return context.runBlocking(() -> identify(request.token));
    }

    /** The application's own code runs here, and using the database needs a request context. */
    @ActivateRequestContext
    SecurityIdentity identify(String token) {
        McpConnection connection;
        McpAccess access;
        try {
            connection = tokens.findConnection(token).orElse(null);
            access = connection == null ? null : accessProvider.resolve(connection);
        } catch (RuntimeException e) {
            // Not a 401: the app would throw its tokens away because our database was down for a moment.
            log.error("Could not check an agent's access", e);
            throw new McpRefusal(503, "temporarily_unavailable", "Please try again later").toException();
        }

        if (connection == null) {
            throw new McpRefusal(401, "invalid_token", "The access token is invalid or expired").toException();
        }
        if (!limiter.allow(McpRateLimiter.Limit.MCP, connection.id())) {
            throw new McpRefusal(429, "too_many_requests", "Too many requests, slow down").toException();
        }
        if (!(access instanceof McpAccess.Allowed user)) {
            String reason = access instanceof McpAccess.Denied denied ? denied.reason() : "Agent access is not allowed";
            throw new McpRefusal(403, "access_denied", reason).toException();
        }

        UserPrincipal principal = principal(connection, user);
        return QuarkusSecurityIdentity.builder()
                .setPrincipal(principal)
                .addRoles(principal.getAuthorities())
                .addCredential(principal.getCredential())
                .addAttribute(McpConnection.IDENTITY_ATTRIBUTE, connection)
                .build();
    }

    private static UserPrincipal principal(McpConnection connection, McpAccess.Allowed user) {
        Set<String> authorities = user.authorities().stream().map(a -> a.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());

        JwtClaims claims = new JwtClaims();
        claims.setSubject(connection.userId());
        claims.setStringClaim(Claims.preferred_username.name(), user.username());
        claims.setStringClaim(Claims.email.name(), user.email());
        claims.setStringClaim(Claims.full_name.name(), user.fullName());
        claims.setStringClaim(UserPrincipal.currentTenant, connection.tenantId());
        claims.setStringClaim(UserPrincipal.sessionState, connection.id());
        claims.setClaim(UserPrincipal.tenantAccess, jsonArray(List.of(connection.tenantId())));
        claims.setClaim(UserPrincipal.permissions, jsonArray(authorities));

        // The principal prints its credential, so this is the id of the connection and never the token.
        UserPrincipal principal = new UserPrincipal(claims, new TokenCredential(connection.id(), "mcp"));
        principal.setTimezone(ZoneId.systemDefault().getId());
        return principal;
    }

    private static Object jsonArray(Collection<String> values) {
        return Json.createArrayBuilder(values).build();
    }
}
