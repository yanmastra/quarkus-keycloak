package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.security.Authenticated;
import io.yanmastra.authentication.payload.UserTokenPayload;
import io.yanmastra.authentication.security.AuthenticationService;
import io.yanmastra.authentication.utils.CookieSessionUtils;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthClient;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthConnection;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthToken;
import io.yanmastra.quarkus.mcpoauth.security.McpTokens;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Prepares what the tests need over HTTP, so the same tests also run against a native build. */
@Path("/")
public class TestResource {

    @Inject
    EntityManager em;
    @Inject
    TestAccessProvider access;
    @Inject
    AuthenticationService authenticationService;

    @GET
    @Authenticated
    @Path("web/me")
    public String me(@Context SecurityContext context) {
        return "web page of " + context.getUserPrincipal().getName();
    }

    /** Until the extension has its own consent page and token endpoint, this makes connections. */
    @POST
    @Transactional
    @Path("test/connect")
    public String connect(@QueryParam("tenant") String tenant, @QueryParam("user") String user,
                          @QueryParam("scope") @DefaultValue("it:read") String scope,
                          @QueryParam("tokenScope") String tokenScope,
                          @QueryParam("type") @DefaultValue("ACCESS") McpOAuthToken.Type type,
                          @QueryParam("state") @DefaultValue("ok") String state) {
        Instant past = Instant.now().minusSeconds(1);
        Instant future = Instant.now().plusSeconds(600);

        McpOAuthClient client = new McpOAuthClient();
        client.clientId = "nmc_" + UUID.randomUUID();
        client.name = "Test app";
        client.redirectUris = "http://localhost/callback";
        client.authMethod = "none";
        em.persist(client);

        McpOAuthConnection connection = new McpOAuthConnection();
        connection.tenantId = tenant;
        connection.userId = user;
        connection.client = client;
        connection.scope = scope;
        connection.expiresAt = state.equals("connection-expired") ? past : future;
        connection.revokedAt = state.equals("connection-revoked") ? past : null;
        em.persist(connection);

        String value = "nma_" + UUID.randomUUID();
        McpOAuthToken token = new McpOAuthToken();
        token.connection = connection;
        token.tokenHash = McpTokens.hash(value);
        token.type = type;
        token.scope = tokenScope == null ? scope : tokenScope;
        token.expiresAt = state.equals("token-expired") ? past : future;
        token.revokedAt = state.equals("token-revoked") ? past : null;
        em.persist(token);
        return value;
    }

    @POST
    @Path("test/access")
    public void access(@QueryParam("tenant") String tenant, @QueryParam("on") boolean on) {
        if (on) access.switchedOff.remove(tenant);
        else access.switchedOff.add(tenant);
    }

    @POST
    @Path("test/broken")
    public void broken(@QueryParam("broken") boolean broken) {
        access.broken = broken;
    }

    @POST
    @Path("test/web-login")
    public Response webLogin(@QueryParam("user") @DefaultValue("web-user") String user) {
        Map<String, Object> login = authenticationService.createAccessToken(new WebUser(user));
        return CookieSessionUtils.createSessionCookie(login, Response.ok(login)).build();
    }

    public record WebUser(String id) implements UserTokenPayload {
        @Override public String getId() { return id; }
        @Override public String getUsername() { return id; }
        @Override public String getEmail() { return id + "@example.com"; }
        @Override public String getFullName() { return "Web User"; }
        @Override public Set<String> getPermission() { return Set.of("tenant"); }
        @Override public Map<String, Object> getAttributes() { return Map.of(); }
        @Override public String getCurrentTenant() { return "shop-a"; }
    }
}
