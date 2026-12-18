package io.yanmastra.quarkus.mcpoauth.it;

import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Does what an AI app and its user do to connect. */
final class OAuth {

    static final String BASE = "https://app.example.com";
    static final String RESOURCE = BASE + "/mcp";
    static final String REDIRECT = "https://agent.example.org/callback";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern REQUEST_TOKEN = Pattern.compile("name=\"request_token\" value=\"([^\"]+)\"");

    record Client(String id, String secret) {
    }

    record Tokens(String access, String refresh, String scope) {
    }

    /** One authorization request, with its PKCE values. */
    static final class Request {
        final Client client;
        final String verifier = random();
        final Map<String, String> params = new LinkedHashMap<>();

        Request(Client client) {
            this.client = client;
            params.put("response_type", "code");
            params.put("client_id", client.id());
            params.put("redirect_uri", REDIRECT);
            params.put("code_challenge", challenge(verifier));
            params.put("code_challenge_method", "S256");
            params.put("resource", RESOURCE);
            params.put("state", "state-" + random().substring(0, 8));
        }

        Request with(String name, String value) {
            if (value == null) params.remove(name);
            else params.put(name, value);
            return this;
        }
    }

    private OAuth() {
    }

    static RequestSpecification http() {
        return given().redirects().follow(false);
    }

    static Client register(String authMethod, String name, String... redirectUris) {
        Map<String, Object> body = new HashMap<>();
        body.put("redirect_uris", redirectUris.length == 0 ? List.of(REDIRECT) : List.of(redirectUris));
        body.put("client_name", name);
        body.put("token_endpoint_auth_method", authMethod);
        body.put("grant_types", List.of("authorization_code", "refresh_token"));
        Response answer = http().contentType("application/json").body(body).post("/oauth/register");
        answer.then().statusCode(201);
        return new Client(answer.path("client_id"), answer.path("client_secret"));
    }

    static Client register() {
        return register("none", "Test agent");
    }

    /** Web login cookie of this user, sent by hand because the test client keeps secure cookies from http. */
    static String login(String user) {
        return "auth-identifier=" + given().queryParam("user", user).post("/test/web-login").then().statusCode(200).extract().cookie("auth-identifier");
    }

    static Response authorize(String cookie, Request request) {
        RequestSpecification spec = http().queryParams(request.params);
        if (cookie != null) spec.header("Cookie", cookie);
        return spec.get("/oauth/authorize");
    }

    static String requestToken(Response consentPage) {
        Matcher matcher = REQUEST_TOKEN.matcher(consentPage.asString());
        assertTrue(matcher.find(), "no consent form in: " + consentPage.asString());
        return matcher.group(1);
    }

    static Response decide(String cookie, String requestToken, String tenant, String decision, boolean write) {
        RequestSpecification spec = http().header("Cookie", cookie).contentType("application/x-www-form-urlencoded")
                .formParam("request_token", requestToken).formParam("decision", decision);
        if (tenant != null) spec.formParam("tenant", tenant);
        if (write) spec.formParam("write", "on");
        return spec.post("/oauth/authorize/decision");
    }

    /** Logs in, opens the consent page and allows; answers with the code. */
    static String code(String user, String tenant, Request request, boolean write) {
        String cookie = login(user);
        Response page = authorize(cookie, request);
        page.then().statusCode(200);
        Response redirect = decide(cookie, requestToken(page), tenant, "allow", write);
        redirect.then().statusCode(302);
        Map<String, String> query = query(redirect.header("Location"));
        assertTrue(query.containsKey("code"), redirect.header("Location"));
        return query.get("code");
    }

    static Response exchange(Request request, String code) {
        return token(request.client, "grant_type", "authorization_code", "code", code, "redirect_uri", REDIRECT,
                "code_verifier", request.verifier, "resource", RESOURCE);
    }

    static Response refresh(Client client, String refreshToken) {
        return token(client, "grant_type", "refresh_token", "refresh_token", refreshToken);
    }

    /** Public apps send their id in the form, the others their id and secret in a Basic header. */
    static Response token(Client client, String... form) {
        RequestSpecification spec = http().contentType("application/x-www-form-urlencoded");
        if (client.secret() == null) spec.formParam("client_id", client.id());
        else spec.auth().preemptive().basic(client.id(), client.secret());
        for (int i = 0; i < form.length; i += 2) spec.formParam(form[i], form[i + 1]);
        return spec.post("/oauth/token");
    }

    static Response revoke(Client client, String token) {
        RequestSpecification spec = http().contentType("application/x-www-form-urlencoded").formParam("token", token);
        if (client.secret() == null) spec.formParam("client_id", client.id());
        else spec.auth().preemptive().basic(client.id(), client.secret());
        return spec.post("/oauth/revoke");
    }

    static Tokens tokens(Response answer) {
        answer.then().statusCode(200);
        return new Tokens(answer.path("access_token"), answer.path("refresh_token"), answer.path("scope"));
    }

    /** The whole flow for this user and tenant. */
    static Tokens connect(Client client, String user, String tenant) {
        Request request = new Request(client);
        return tokens(exchange(request, code(user, tenant, request, false)));
    }

    static Map<String, String> query(String location) {
        Map<String, String> query = new LinkedHashMap<>();
        String raw = URI.create(location).getRawQuery();
        if (raw == null) return query;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            query.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return query;
    }

    static String random() {
        byte[] bytes = new byte[48];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
