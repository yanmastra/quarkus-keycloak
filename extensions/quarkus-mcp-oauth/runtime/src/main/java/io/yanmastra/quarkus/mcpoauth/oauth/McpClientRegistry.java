package io.yanmastra.quarkus.mcpoauth.oauth;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthClient;
import io.yanmastra.quarkus.mcpoauth.security.McpTokens;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Knows the AI apps: those that registered themselves (RFC 7591), and those whose client id is the https address of
 * their Client ID Metadata Document.
 */
@ApplicationScoped
public class McpClientRegistry {

    private static final Logger log = Logger.getLogger(McpClientRegistry.class);
    private static final Set<String> AUTH_METHODS = Set.of("none", "client_secret_post", "client_secret_basic");
    private static final Set<String> GRANT_TYPES = Set.of("authorization_code", "refresh_token");
    private static final Duration METADATA_CACHE = Duration.ofHours(24);
    private static final Duration METADATA_STALE_LIMIT = Duration.ofDays(7);
    static final int MAX_REDIRECT_URIS = 5;
    static final int MAX_NAME = 100;

    @Inject
    McpOAuthStore store;
    @Inject
    McpTokens tokens;
    @Inject
    McpMetadataFetcher fetcher;

    /** What an app's metadata document says, after checking. */
    public record Metadata(String clientId, String name, String clientUri, List<String> redirectUris) {
    }

    /** A refused registration or document. */
    public static class Invalid extends Exception {
        final String error;

        Invalid(String error, String message) {
            super(message, null, false, false);
            this.error = error;
        }
    }

    // ---------------------------------------------------------------- registration

    /** Registers an app and answers with what it must know, the secret included, which is shown only here. */
    public JsonObject register(JsonObject request) throws Invalid {
        List<String> redirectUris = redirectUris(request.getValue("redirect_uris"));
        String name = name(request.getValue("client_name"), URI.create(redirectUris.get(0)).getHost());

        String authMethod = text(request.getValue("token_endpoint_auth_method"), "token_endpoint_auth_method");
        if (authMethod == null) authMethod = "client_secret_basic";
        if (!AUTH_METHODS.contains(authMethod)) throw new Invalid("invalid_client_metadata", "token_endpoint_auth_method must be one of " + AUTH_METHODS);

        List<String> grantTypes = list(request.getValue("grant_types"), "grant_types", List.of("authorization_code"));
        if (!GRANT_TYPES.containsAll(grantTypes)) throw new Invalid("invalid_client_metadata", "grant_types may only be " + GRANT_TYPES);
        List<String> responseTypes = list(request.getValue("response_types"), "response_types", List.of("code"));
        if (!List.of("code").containsAll(responseTypes)) throw new Invalid("invalid_client_metadata", "response_types may only be code");

        String clientUri = text(request.getValue("client_uri"), "client_uri");
        if (clientUri != null && !isHttpsUrl(clientUri)) clientUri = null;

        McpOAuthClient client = new McpOAuthClient();
        client.clientId = tokens.newValue("c");
        client.name = name;
        client.clientUri = clientUri;
        client.redirectUris = String.join("\n", redirectUris);
        client.authMethod = authMethod;
        String secret = null;
        if (!authMethod.equals("none")) {
            secret = tokens.newValue("s");
            client.secretHash = McpTokens.hash(secret);
        }
        store.saveClient(client);
        log.infof("App registered: %s (%s)", name, client.clientId);

        JsonObject answer = new JsonObject()
                .put("client_id", client.clientId)
                .put("client_id_issued_at", client.createdAt.getEpochSecond())
                .put("client_name", name)
                .put("redirect_uris", new JsonArray(redirectUris))
                .put("grant_types", new JsonArray(grantTypes))
                .put("response_types", new JsonArray(responseTypes))
                .put("token_endpoint_auth_method", authMethod);
        if (clientUri != null) answer.put("client_uri", clientUri);
        if (secret != null) answer.put("client_secret", secret).put("client_secret_expires_at", 0);
        return answer;
    }

    // ---------------------------------------------------------------- lookup

    /**
     * The app with this client id. For a metadata document address, its document is fetched when it isn't known or
     * was fetched more than a day ago. Must not be called inside a database transaction.
     */
    public Optional<McpOAuthClient> find(String clientId) throws Invalid {
        if (clientId == null || clientId.isBlank() || clientId.length() > 512) return Optional.empty();
        Optional<McpOAuthClient> known = store.findClient(clientId);
        if (!clientId.startsWith("https://")) return known;

        Instant now = Instant.now();
        if (known.isPresent() && known.get().metadataFetchedAt != null && known.get().metadataFetchedAt.isAfter(now.minus(METADATA_CACHE))) {
            return known;
        }
        try {
            return Optional.of(saveMetadata(read(clientId, fetcher.fetch(clientId))));
        } catch (Invalid e) {
            // A short outage of the app's website shouldn't end its connections at once.
            if (known.isPresent() && known.get().metadataFetchedAt != null && known.get().metadataFetchedAt.isAfter(now.minus(METADATA_STALE_LIMIT))) {
                log.warnf("Using the stored metadata of %s: %s", clientId, e.getMessage());
                return known;
            }
            throw e;
        }
    }

    private McpOAuthClient saveMetadata(Metadata metadata) {
        try {
            return store.saveMetadataClient(metadata);
        } catch (RuntimeException e) {
            // Two first requests at the same time: the other one stored it.
            return store.findClient(metadata.clientId()).orElseThrow(() -> e);
        }
    }

    static Metadata read(String url, JsonObject document) throws Invalid {
        if (!url.equals(document.getValue("client_id"))) {
            throw new Invalid("invalid_client", "The client_id in the metadata document must be its own address");
        }
        // We accept only public clients (PKCE, no client authentication). An app may list several methods it can use
        // (ChatGPT: ["none", "private_key_jwt"], with the older single field saying "private_key_jwt"); it then picks
        // one we offer in our token_endpoint_auth_methods_supported, which for metadata documents is only "none".
        Object methods = document.getValue("token_endpoint_auth_methods_supported");
        String method = text(document.getValue("token_endpoint_auth_method"), "token_endpoint_auth_method");
        boolean publicClient = methods instanceof JsonArray list ? list.contains("none") : method == null || method.equals("none");
        if (!publicClient) {
            throw new Invalid("invalid_client", "Only token_endpoint_auth_method none is supported for metadata documents");
        }
        List<String> redirectUris = redirectUris(document.getValue("redirect_uris"));
        String clientUri = text(document.getValue("client_uri"), "client_uri");
        return new Metadata(url, name(document.getValue("client_name"), URI.create(url).getHost()),
                clientUri != null && isHttpsUrl(clientUri) ? clientUri : null, redirectUris);
    }

    /** The app, if the given secret proves it; apps without a secret need none. */
    public Optional<McpOAuthClient> authenticate(String clientId, String secret) {
        if (clientId == null) return Optional.empty();
        Optional<McpOAuthClient> client = store.findClient(clientId);
        if (client.isEmpty()) return Optional.empty();
        if (client.get().secretHash == null) return client;
        if (secret == null) return Optional.empty();
        boolean same = MessageDigest.isEqual(client.get().secretHash.getBytes(StandardCharsets.US_ASCII),
                McpTokens.hash(secret).getBytes(StandardCharsets.US_ASCII));
        return same ? client : Optional.empty();
    }

    /**
     * Exact match with a registered address, except that a loopback address may use another port (RFC 8252), which
     * command-line apps need.
     */
    public static boolean redirectMatches(McpOAuthClient client, String redirectUri) {
        if (redirectUri == null) return false;
        for (String registered : client.redirectUris.split("\n")) {
            if (registered.equals(redirectUri)) return true;
            try {
                URI a = URI.create(registered);
                URI b = URI.create(redirectUri);
                if ("http".equals(a.getScheme()) && "http".equals(b.getScheme()) && isLoopback(a.getHost())
                        && Objects.equals(a.getHost(), b.getHost()) && Objects.equals(a.getRawPath(), b.getRawPath())
                        && Objects.equals(a.getRawQuery(), b.getRawQuery()) && b.getRawUserInfo() == null && b.getRawFragment() == null) {
                    return true;
                }
            } catch (IllegalArgumentException ignored) {
                // not an address
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- checks

    private static List<String> redirectUris(Object value) throws Invalid {
        if (!(value instanceof JsonArray array) || array.isEmpty() || array.size() > MAX_REDIRECT_URIS) {
            throw new Invalid("invalid_redirect_uri", "redirect_uris must list 1 to " + MAX_REDIRECT_URIS + " addresses");
        }
        List<String> uris = new ArrayList<>();
        for (Object uri : array) {
            String problem = uri instanceof String s ? redirectUriProblem(s) : "must be text";
            if (problem != null) throw new Invalid("invalid_redirect_uri", "Redirect address " + uri + " " + problem);
            if (!uris.contains(uri)) uris.add((String) uri);
        }
        return uris;
    }

    /** Null when the address may be used to send codes to. */
    static String redirectUriProblem(String value) {
        if (value.length() > 2000) return "is too long";
        if (value.contains("*")) return "may not contain wildcards";
        URI uri;
        try {
            uri = new URI(value);
        } catch (Exception e) {
            return "is not a valid address";
        }
        if (!uri.isAbsolute() || uri.getHost() == null) return "must be absolute";
        if (uri.getRawUserInfo() != null) return "may not contain a user name";
        if (uri.getRawFragment() != null) return "may not contain a fragment";
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (scheme.equals("https")) return null;
        if (scheme.equals("http") && isLoopback(uri.getHost())) return null;
        return "must use https, or http on localhost";
    }

    static boolean isLoopback(String host) {
        return host != null && (host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1") || host.equals("[::1]"));
    }

    private static boolean isHttpsUrl(String value) {
        try {
            URI uri = new URI(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String name(Object value, String fallback) throws Invalid {
        String name = text(value, "client_name");
        if (name == null || name.isBlank()) name = fallback;
        name = name.strip().replaceAll("\\p{Cntrl}", " ");
        if (name.length() > MAX_NAME) throw new Invalid("invalid_client_metadata", "client_name may have at most " + MAX_NAME + " characters");
        return name;
    }

    private static String text(Object value, String field) throws Invalid {
        if (value == null) return null;
        if (!(value instanceof String s)) throw new Invalid("invalid_client_metadata", field + " must be text");
        return s;
    }

    private static List<String> list(Object value, String field, List<String> fallback) throws Invalid {
        if (value == null) return fallback;
        if (!(value instanceof JsonArray array)) throw new Invalid("invalid_client_metadata", field + " must be a list");
        List<String> items = new ArrayList<>();
        for (Object item : array) {
            if (!(item instanceof String s)) throw new Invalid("invalid_client_metadata", field + " must list text");
            items.add(s);
        }
        return items.isEmpty() ? fallback : items;
    }
}
