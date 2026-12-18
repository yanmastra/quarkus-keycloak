package io.yanmastra.quarkus.mcpoauth.oauth;

import io.quarkus.arc.Arc;
import io.quarkus.arc.ManagedContext;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.vertx.http.runtime.security.QuarkusHttpUser;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.yanmastra.quarkus.mcpoauth.McpAccessProvider;
import io.yanmastra.quarkus.mcpoauth.McpConsentPage;
import io.yanmastra.quarkus.mcpoauth.McpOAuthConfig;
import io.yanmastra.quarkus.mcpoauth.McpTenant;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The OAuth endpoints an AI app uses to connect: discovery documents, registration, consent, tokens and revocation.
 * Plain Vert.x routes, so that no error page or exception mapper of the application changes their answers.
 */
@ApplicationScoped
public class McpOAuthRoutes {

    private static final Logger log = Logger.getLogger(McpOAuthRoutes.class);

    public static final String RESOURCE_METADATA = "/.well-known/oauth-protected-resource";
    public static final String SERVER_METADATA = "/.well-known/oauth-authorization-server";
    public static final String REGISTER = "/oauth/register";
    public static final String AUTHORIZE = "/oauth/authorize";
    public static final String DECISION = "/oauth/authorize/decision";
    public static final String TOKEN = "/oauth/token";
    public static final String REVOKE = "/oauth/revoke";

    /** Before the application's own routes, which may match every path. */
    private static final int ORDER = -1;
    private static final int MAX_BODY = 64 * 1024;

    @Inject
    McpOAuthConfig config;
    @Inject
    McpOAuthStore store;
    @Inject
    McpClientRegistry registry;
    @Inject
    McpRequestSigner signer;
    @Inject
    McpRateLimiter limiter;
    @Inject
    McpConsentPage pages;
    @Inject
    McpAccessProvider accessProvider;

    @ConfigProperty(name = "quarkus.mcp.server.http.root-path", defaultValue = "/mcp")
    String mcpPath;

    void routes(@Observes Router router) {
        if (!config.enabled()) return;
        BodyHandler body = BodyHandler.create(false).setBodyLimit(MAX_BODY);

        router.get(RESOURCE_METADATA).order(ORDER).handler(api(this::resourceMetadata));
        router.get(RESOURCE_METADATA + "/*").order(ORDER).handler(api(this::resourceMetadata));
        router.get(SERVER_METADATA).order(ORDER).handler(api(this::serverMetadata));
        router.post(REGISTER).order(ORDER).handler(body).blockingHandler(api(this::register), false);
        router.get(AUTHORIZE).order(ORDER).blockingHandler(page(this::authorize), false);
        router.post(DECISION).order(ORDER).handler(body).blockingHandler(page(this::decision), false);
        router.post(TOKEN).order(ORDER).handler(body).blockingHandler(api(this::token), false);
        router.post(REVOKE).order(ORDER).handler(body).blockingHandler(api(this::revoke), false);
        for (String path : List.of(RESOURCE_METADATA, RESOURCE_METADATA + "/*", SERVER_METADATA, REGISTER, TOKEN, REVOKE)) {
            router.options(path).order(ORDER).handler(ctx -> cors(ctx.response())
                    .putHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
                    .putHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, MCP-Protocol-Version")
                    .putHeader("Access-Control-Max-Age", "3600")
                    .setStatusCode(204).end());
        }
    }

    // ---------------------------------------------------------------- discovery (RFC 9728, RFC 8414)

    private void resourceMetadata(RoutingContext ctx) {
        json(ctx, 200, new JsonObject()
                .put("resource", resource())
                .put("authorization_servers", new JsonArray().add(base()))
                .put("scopes_supported", new JsonArray(scopes()))
                .put("bearer_methods_supported", new JsonArray().add("header"))
                .put("resource_name", config.applicationName()), "public, max-age=300");
    }

    private void serverMetadata(RoutingContext ctx) {
        JsonArray authMethods = new JsonArray().add("none").add("client_secret_post").add("client_secret_basic");
        json(ctx, 200, new JsonObject()
                .put("issuer", base())
                .put("authorization_endpoint", base() + AUTHORIZE)
                .put("token_endpoint", base() + TOKEN)
                .put("registration_endpoint", base() + REGISTER)
                .put("revocation_endpoint", base() + REVOKE)
                .put("scopes_supported", new JsonArray(scopes()))
                .put("response_types_supported", new JsonArray().add("code"))
                .put("response_modes_supported", new JsonArray().add("query"))
                .put("grant_types_supported", new JsonArray().add("authorization_code").add("refresh_token"))
                .put("token_endpoint_auth_methods_supported", authMethods)
                .put("revocation_endpoint_auth_methods_supported", authMethods)
                .put("code_challenge_methods_supported", new JsonArray().add("S256"))
                .put("client_id_metadata_document_supported", true)
                .put("authorization_response_iss_parameter_supported", true), "public, max-age=300");
    }

    // ---------------------------------------------------------------- registration (RFC 7591)

    private void register(RoutingContext ctx) {
        if (!limiter.allow(McpRateLimiter.Limit.REGISTER, clientAddress(ctx))) {
            oauthError(ctx, 429, "too_many_requests", "Too many registrations, try again later");
            return;
        }
        JsonObject request;
        try {
            request = ctx.body().asJsonObject();
        } catch (RuntimeException e) {
            request = null;
        }
        if (request == null) {
            oauthError(ctx, 400, "invalid_client_metadata", "The body must be a JSON object");
            return;
        }
        try {
            json(ctx, 201, registry.register(request), "no-store");
        } catch (McpClientRegistry.Invalid e) {
            oauthError(ctx, 400, e.error, e.getMessage());
        }
    }

    // ---------------------------------------------------------------- consent

    private void authorize(RoutingContext ctx) {
        String host = ctx.request().authority() == null ? null : ctx.request().authority().host();
        String baseHost = URI.create(base()).getHost();
        if (host != null && !host.equalsIgnoreCase(baseHost) && !McpClientRegistry.isLoopback(host)) {
            // Login cookies are per domain: consent only on the one public address.
            redirect(ctx, base() + ctx.request().uri());
            return;
        }

        MultiMap query = ctx.queryParams();
        for (String name : query.names()) {
            if (query.getAll(name).size() > 1) {
                message(ctx, 400, "This link is not valid", "The parameter " + name + " is repeated. Go back to the app and try again.");
                return;
            }
        }
        String clientId = query.get("client_id");
        String redirectUri = query.get("redirect_uri");
        String state = query.get("state");

        McpOAuthClient client;
        try {
            client = registry.find(clientId).orElse(null);
        } catch (McpClientRegistry.Invalid e) {
            message(ctx, 400, "This app can't be connected", e.getMessage());
            return;
        }
        // Never redirect to an address we don't know belongs to the app.
        if (client == null) {
            message(ctx, 400, "Unknown app", "This app is not registered. Go back to the app and connect again.");
            return;
        }
        if (!McpClientRegistry.redirectMatches(client, redirectUri)) {
            message(ctx, 400, "This link is not valid", "The app's return address is not one it registered.");
            return;
        }

        if (!"code".equals(query.get("response_type"))) {
            redirectError(ctx, redirectUri, "unsupported_response_type", "Only response_type=code is supported", state);
            return;
        }
        String challenge = query.get("code_challenge");
        if (!McpPkce.isChallenge(challenge) || !"S256".equals(query.get("code_challenge_method"))) {
            redirectError(ctx, redirectUri, "invalid_request", "PKCE with code_challenge_method=S256 is required", state);
            return;
        }
        // Optional, because this server has only one resource; another one is refused.
        if (query.get("resource") != null && !isResource(query.get("resource"))) {
            redirectError(ctx, redirectUri, "invalid_target", "resource must be " + resource(), state);
            return;
        }
        // Offered whenever the application has tools that change things: apps ask for the scopes in the challenge
        // or none at all, and the user decides here. Unticked by default.
        boolean writeRequested = config.writeEnabled();

        Optional<String> user = webUser(ctx);
        if (user.isEmpty()) {
            redirect(ctx, accessProvider.loginPath(localPath(ctx)));
            return;
        }
        List<McpTenant> tenants = accessProvider.connectableTenants(user.get());
        if (tenants.isEmpty()) {
            message(ctx, 403, "You can't connect apps", "Your account can't connect AI apps to " + config.applicationName() + ".");
            return;
        }
        List<McpTenant> open = tenants.stream().filter(McpTenant::accessEnabled).toList();
        if (open.isEmpty()) {
            String settings = accessProvider.accessSettingsPath(tenants.get(0).id());
            sendPage(ctx, 403, pages.message(new McpConsentPage.Message(config.applicationName(), "Agent access is turned off",
                    "Switch agent access on first, then connect the app again.", settings, "Open the settings")));
            return;
        }

        JsonObject request = new JsonObject().put("u", user.get()).put("c", client.clientId).put("r", redirectUri)
                .put("ch", challenge).put("s", state).put("w", writeRequested);
        sendPage(ctx, 200, pages.consent(new McpConsentPage.Consent(config.applicationName(), client.name,
                URI.create(redirectUri).getHost(), open, writeRequested, DECISION, signer.sign(request))));
    }

    private void decision(RoutingContext ctx) {
        String origin = ctx.request().getHeader("Origin");
        if (origin != null && !origin.equalsIgnoreCase(origin(base())) && !origin.equalsIgnoreCase(origin(requestBase(ctx)))) {
            message(ctx, 403, "This form can't be sent from here", "Go back to the app and connect again.");
            return;
        }
        MultiMap form = ctx.request().formAttributes();
        JsonObject request = signer.verify(form.get("request_token")).orElse(null);
        if (request == null) {
            message(ctx, 400, "This page has expired", "Go back to the app and connect again.");
            return;
        }
        String user = webUser(ctx).orElse(null);
        if (!request.getString("u").equals(user)) {
            message(ctx, 403, "Please log in again", "You are no longer logged in as the user who opened this page. Go back to the app and connect again.");
            return;
        }
        McpOAuthClient client = store.findClient(request.getString("c")).orElse(null);
        String redirectUri = request.getString("r");
        if (client == null || !McpClientRegistry.redirectMatches(client, redirectUri)) {
            message(ctx, 400, "Unknown app", "This app is no longer registered. Go back to the app and connect again.");
            return;
        }
        String state = request.getString("s");
        if (!"allow".equals(form.get("decision"))) {
            redirectError(ctx, redirectUri, "access_denied", "The user denied access", state);
            return;
        }

        String tenantId = form.get("tenant");
        McpTenant tenant = accessProvider.connectableTenants(user).stream()
                .filter(t -> t.id().equals(tenantId)).findFirst().orElse(null);
        if (tenant == null) {
            message(ctx, 403, "You can't connect this", "You can't connect apps to the chosen account.");
            return;
        }
        if (!tenant.accessEnabled()) {
            sendPage(ctx, 403, pages.message(new McpConsentPage.Message(config.applicationName(), "Agent access is turned off",
                    "Switch agent access on first, then connect the app again.", accessProvider.accessSettingsPath(tenant.id()), "Open the settings")));
            return;
        }

        boolean write = request.getBoolean("w", false) && config.writeEnabled() && "on".equals(form.get("write"));
        String scope = config.scopes().read() + (write ? " " + config.scopes().write() : "");
        String code = store.connect(client.clientId, tenant.id(), user, scope, redirectUri, request.getString("ch"));

        Map<String, String> params = new LinkedHashMap<>();
        params.put("code", code);
        if (state != null) params.put("state", state);
        params.put("iss", base());
        redirect(ctx, withParams(redirectUri, params));
    }

    // ---------------------------------------------------------------- tokens (RFC 6749, RFC 7009)

    private void token(RoutingContext ctx) {
        if (!limiter.allow(McpRateLimiter.Limit.TOKEN, clientAddress(ctx))) {
            oauthError(ctx, 429, "too_many_requests", "Too many requests, try again later");
            return;
        }
        MultiMap form = form(ctx);
        if (form == null) return;
        McpOAuthClient client = authenticateClient(ctx, form);
        if (client == null) return;

        String resource = form.get("resource");
        if (resource != null && !isResource(resource)) {
            oauthError(ctx, 400, "invalid_target", "resource must be " + resource());
            return;
        }
        McpOAuthStore.Grant grant;
        switch (String.valueOf(form.get("grant_type"))) {
            case "authorization_code" -> {
                if (form.get("code") == null || form.get("redirect_uri") == null || form.get("code_verifier") == null) {
                    oauthError(ctx, 400, "invalid_request", "code, redirect_uri and code_verifier are required");
                    return;
                }
                grant = store.exchangeCode(client, form.get("code"), form.get("redirect_uri"), form.get("code_verifier"));
            }
            case "refresh_token" -> {
                if (form.get("refresh_token") == null) {
                    oauthError(ctx, 400, "invalid_request", "refresh_token is required");
                    return;
                }
                grant = store.refresh(client, form.get("refresh_token"), form.get("scope"));
            }
            default -> {
                oauthError(ctx, 400, "unsupported_grant_type", "grant_type must be authorization_code or refresh_token");
                return;
            }
        }
        if (grant.error() != null) {
            oauthError(ctx, 400, grant.error(), grant.description());
            return;
        }
        McpOAuthStore.Issued issued = grant.issued();
        json(ctx, 200, new JsonObject()
                .put("access_token", issued.accessToken())
                .put("token_type", "Bearer")
                .put("expires_in", issued.expiresIn())
                .put("refresh_token", issued.refreshToken())
                .put("scope", issued.scope()), "no-store");
    }

    private void revoke(RoutingContext ctx) {
        if (!limiter.allow(McpRateLimiter.Limit.TOKEN, clientAddress(ctx))) {
            oauthError(ctx, 429, "too_many_requests", "Too many requests, try again later");
            return;
        }
        MultiMap form = form(ctx);
        if (form == null) return;
        McpOAuthClient client = authenticateClient(ctx, form);
        if (client == null) return;
        if (form.get("token") == null) {
            oauthError(ctx, 400, "invalid_request", "token is required");
            return;
        }
        store.revokeToken(client, form.get("token"));
        cors(ctx.response()).putHeader("Cache-Control", "no-store").setStatusCode(200).end();
    }

    /** The form of a token or revocation request; null when it was answered with an error. */
    private MultiMap form(RoutingContext ctx) {
        String type = ctx.request().getHeader("Content-Type");
        if (type == null || !type.toLowerCase().startsWith("application/x-www-form-urlencoded")) {
            oauthError(ctx, 400, "invalid_request", "The body must be application/x-www-form-urlencoded");
            return null;
        }
        MultiMap form = ctx.request().formAttributes();
        for (String name : form.names()) {
            if (form.getAll(name).size() > 1) {
                oauthError(ctx, 400, "invalid_request", name + " is repeated");
                return null;
            }
        }
        return form;
    }

    /** The app making the request, or null when it was answered with invalid_client. */
    private McpOAuthClient authenticateClient(RoutingContext ctx, MultiMap form) {
        String clientId = form.get("client_id");
        String secret = form.get("client_secret");
        String header = ctx.request().getHeader("Authorization");
        boolean basic = header != null && header.regionMatches(true, 0, "Basic ", 0, 6);
        if (basic) {
            try {
                String decoded = new String(Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8);
                int colon = decoded.indexOf(':');
                String basicId = URLDecoder.decode(colon < 0 ? decoded : decoded.substring(0, colon), StandardCharsets.UTF_8);
                if (clientId != null && !clientId.equals(basicId)) {
                    oauthError(ctx, 400, "invalid_request", "client_id differs from the Authorization header");
                    return null;
                }
                clientId = basicId;
                secret = colon < 0 ? null : URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                clientId = null;
            }
        }
        McpOAuthClient client = registry.authenticate(clientId, secret).orElse(null);
        if (client == null) {
            if (basic) ctx.response().putHeader("WWW-Authenticate", "Basic realm=\"" + config.applicationName().replace("\"", "") + "\"");
            oauthError(ctx, 401, "invalid_client", "Unknown app or wrong secret");
        }
        return client;
    }

    // ---------------------------------------------------------------- helpers

    private Optional<String> webUser(RoutingContext ctx) {
        SecurityIdentity identity = QuarkusHttpUser.getSecurityIdentityBlocking(ctx, null);
        if (identity == null || identity.isAnonymous()) return Optional.empty();
        return accessProvider.webUserId(identity).filter(id -> !id.isBlank());
    }

    /** Path and query of this request, for coming back after the login. */
    private static String localPath(RoutingContext ctx) {
        String uri = ctx.request().uri();
        return uri.startsWith("/") && !uri.startsWith("//") ? uri : AUTHORIZE;
    }

    private String base() {
        String base = config.baseUrl();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private String resource() {
        String path = mcpPath.startsWith("/") ? mcpPath : "/" + mcpPath;
        return base() + (path.endsWith("/") ? path.substring(0, path.length() - 1) : path);
    }

    private boolean isResource(String value) {
        return value != null && (value.equals(resource()) || value.equals(resource() + "/"));
    }

    private List<String> scopes() {
        List<String> scopes = new ArrayList<>();
        scopes.add(config.scopes().read());
        if (config.writeEnabled()) scopes.add(config.scopes().write());
        return scopes;
    }

    private static String requestBase(RoutingContext ctx) {
        return ctx.request().scheme() + "://" + ctx.request().authority();
    }

    private static String origin(String url) {
        URI uri = URI.create(url);
        return uri.getScheme() + "://" + uri.getRawAuthority();
    }

    private static String clientAddress(RoutingContext ctx) {
        return ctx.request().remoteAddress() == null ? "unknown" : ctx.request().remoteAddress().host();
    }

    static String withParams(String uri, Map<String, String> params) {
        StringBuilder out = new StringBuilder(uri);
        char separator = uri.contains("?") ? '&' : '?';
        for (Map.Entry<String, String> param : params.entrySet()) {
            out.append(separator).append(URLEncoder.encode(param.getKey(), StandardCharsets.UTF_8))
                    .append('=').append(URLEncoder.encode(param.getValue(), StandardCharsets.UTF_8));
            separator = '&';
        }
        return out.toString();
    }

    private void redirectError(RoutingContext ctx, String redirectUri, String error, String description, String state) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("error", error);
        params.put("error_description", description);
        if (state != null) params.put("state", state);
        params.put("iss", base());
        redirect(ctx, withParams(redirectUri, params));
    }

    private static void redirect(RoutingContext ctx, String location) {
        ctx.response().setStatusCode(302).putHeader("Location", location).putHeader("Cache-Control", "no-store").end();
    }

    private void message(RoutingContext ctx, int status, String title, String text) {
        sendPage(ctx, status, pages.message(new McpConsentPage.Message(config.applicationName(), title, text, null, null)));
    }

    private static void sendPage(RoutingContext ctx, int status, String html) {
        ctx.response().setStatusCode(status)
                .putHeader("Content-Type", "text/html; charset=utf-8")
                .putHeader("Cache-Control", "no-store")
                .putHeader("Content-Security-Policy", "frame-ancestors 'none'; base-uri 'none'; object-src 'none'")
                .putHeader("X-Frame-Options", "DENY")
                .putHeader("X-Content-Type-Options", "nosniff")
                .putHeader("Referrer-Policy", "same-origin")
                .end(html);
    }

    private static void json(RoutingContext ctx, int status, JsonObject body, String cacheControl) {
        cors(ctx.response()).setStatusCode(status)
                .putHeader("Content-Type", "application/json")
                .putHeader("Cache-Control", cacheControl)
                .end(body.encode());
    }

    private static void oauthError(RoutingContext ctx, int status, String error, String description) {
        json(ctx, status, new JsonObject().put("error", error).put("error_description", description), "no-store");
    }

    /** The JSON endpoints carry no cookies, so any website's app may call them. */
    private static HttpServerResponse cors(HttpServerResponse response) {
        return response.putHeader("Access-Control-Allow-Origin", "*");
    }

    private Handler<RoutingContext> api(Handler<RoutingContext> handler) {
        return guarded(handler, ctx -> oauthError(ctx, 500, "server_error", "Something went wrong, please try again"));
    }

    private Handler<RoutingContext> page(Handler<RoutingContext> handler) {
        return guarded(handler, ctx -> message(ctx, 500, "Something went wrong", "Please go back to the app and try again."));
    }

    /** Runs with a request context, and answers unexpected errors without their details. */
    private static Handler<RoutingContext> guarded(Handler<RoutingContext> handler, Handler<RoutingContext> onError) {
        return ctx -> {
            ManagedContext requestContext = Arc.container().requestContext();
            boolean activated = !requestContext.isActive();
            if (activated) requestContext.activate();
            try {
                handler.handle(ctx);
            } catch (RuntimeException e) {
                log.error("OAuth request " + ctx.request().path() + " failed", e);
                if (!ctx.response().headWritten()) onError.handle(ctx);
            } finally {
                if (activated) requestContext.terminate();
            }
        };
    }
}
