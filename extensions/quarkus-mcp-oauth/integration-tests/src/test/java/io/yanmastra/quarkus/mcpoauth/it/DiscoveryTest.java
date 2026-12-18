package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import io.yanmastra.quarkus.mcpoauth.oauth.McpMetadataFetcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What an app finds before it connects, how it registers, and which metadata documents are never fetched. */
@QuarkusTest
class DiscoveryTest {

    @Test
    void theChallengeLeadsToTheResourceAndTheResourceToTheServer() {
        for (String path : List.of("/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp")) {
            OAuth.http().get(path).then().statusCode(200)
                    .header("Access-Control-Allow-Origin", "*")
                    .body("resource", equalTo(OAuth.RESOURCE))
                    .body("authorization_servers", equalTo(List.of(OAuth.BASE)))
                    .body("scopes_supported", equalTo(List.of("it:read", "it:write")));
        }
        OAuth.http().get("/.well-known/oauth-authorization-server").then().statusCode(200)
                .body("issuer", equalTo(OAuth.BASE))
                .body("authorization_endpoint", equalTo(OAuth.BASE + "/oauth/authorize"))
                .body("token_endpoint", equalTo(OAuth.BASE + "/oauth/token"))
                .body("registration_endpoint", equalTo(OAuth.BASE + "/oauth/register"))
                .body("revocation_endpoint", equalTo(OAuth.BASE + "/oauth/revoke"))
                .body("code_challenge_methods_supported", equalTo(List.of("S256")))
                .body("grant_types_supported", equalTo(List.of("authorization_code", "refresh_token")))
                .body("token_endpoint_auth_methods_supported", hasItem("none"))
                .body("client_id_metadata_document_supported", equalTo(true))
                .body("authorization_response_iss_parameter_supported", equalTo(true));
    }

    @Test
    void theDocumentsDontDependOnTheHostARequestClaims() {
        OAuth.http().header("Host", "evil.example.com").get("/.well-known/oauth-authorization-server").then()
                .statusCode(200).body("issuer", equalTo(OAuth.BASE));
    }

    @Test
    void aWebLoginCookieDoesntMatterOnTheJsonEndpoints() {
        OAuth.http().header("Cookie", OAuth.login("ann")).contentType("application/x-www-form-urlencoded")
                .formParam("client_id", "unknown").formParam("grant_type", "refresh_token").formParam("refresh_token", "x")
                .post("/oauth/token").then().statusCode(401).body("error", equalTo("invalid_client"));
    }

    @Test
    void registrationGivesASecretOnlyToAppsThatUseOne() {
        OAuth.http().contentType("application/json")
                .body(Map.of("redirect_uris", List.of(OAuth.REDIRECT), "client_name", "Public", "token_endpoint_auth_method", "none"))
                .post("/oauth/register").then().statusCode(201).header("Cache-Control", "no-store")
                .body("client_id", containsString("itc_")).body("client_secret", nullValue())
                .body("redirect_uris", equalTo(List.of(OAuth.REDIRECT))).body("token_endpoint_auth_method", equalTo("none"));
        OAuth.http().contentType("application/json").body(Map.of("redirect_uris", List.of(OAuth.REDIRECT)))
                .post("/oauth/register").then().statusCode(201)
                .body("client_secret", containsString("its_")).body("token_endpoint_auth_method", equalTo("client_secret_basic"))
                .body("client_name", equalTo("agent.example.org"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"redirect_uris\":[\"http://agent.example.org/cb\"]}",
            "{\"redirect_uris\":[\"https://*.example.org/cb\"]}",
            "{\"redirect_uris\":[\"https://agent.example.org/cb#x\"]}",
            "{\"redirect_uris\":[\"https://user@agent.example.org/cb\"]}",
            "{\"redirect_uris\":[\"javascript:alert(1)\"]}",
            "{\"redirect_uris\":[\"/relative\"]}",
            "{\"redirect_uris\":[]}",
            "{}",
            "{\"redirect_uris\":[\"https://a.example/1\",\"https://a.example/2\",\"https://a.example/3\",\"https://a.example/4\",\"https://a.example/5\",\"https://a.example/6\"]}"})
    void badReturnAddressesAreRefused(String body) {
        OAuth.http().contentType("application/json").body(body).post("/oauth/register").then()
                .statusCode(400).body("error", equalTo("invalid_redirect_uri"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not json",
            "[]",
            "{\"redirect_uris\":[\"https://a.example/1\"],\"token_endpoint_auth_method\":\"private_key_jwt\"}",
            "{\"redirect_uris\":[\"https://a.example/1\"],\"grant_types\":[\"client_credentials\"]}",
            "{\"redirect_uris\":[\"https://a.example/1\"],\"response_types\":[\"token\"]}",
            "{\"redirect_uris\":[\"https://a.example/1\"],\"client_name\":42}"})
    void badMetadataIsRefused(String body) {
        OAuth.http().contentType("application/json").body(body).post("/oauth/register").then()
                .statusCode(400).body("error", equalTo("invalid_client_metadata"));
    }

    @Test
    void longNamesAreRefused() {
        OAuth.http().contentType("application/json").body(Map.of("redirect_uris", List.of(OAuth.REDIRECT), "client_name", "x".repeat(101)))
                .post("/oauth/register").then().statusCode(400).body("error", equalTo("invalid_client_metadata"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://localhost/app.json", "https://127.0.0.1/app.json", "https://10.0.0.1/app.json",
            "https://[::1]/app.json", "https://169.254.169.254/latest/meta-data", "http://example.com/app.json",
            "https://user@example.com/app.json", "https://example.com"})
    void metadataDocumentsOnPrivateOrUnsafeAddressesAreNeverFetched(String clientId) {
        OAuth.authorize(OAuth.login("ann"), new OAuth.Request(new OAuth.Client(clientId, null))).then()
                .statusCode(400).header("Location", nullValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "0.0.0.0",
            "224.0.0.1", "255.255.255.255", "::1", "::", "fc00::1", "fd12::1", "fe80::1", "::ffff:10.0.0.1", "::ffff:127.0.0.1",
            "64:ff9b::a00:1", "2001:db8::1"})
    void privateAddressesAreNotPublic(String address) throws Exception {
        assertFalse(McpMetadataFetcher.isPublic(InetAddress.getByName(address)), address);
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "1.1.1.1", "2606:4700:4700::1111"})
    void publicAddressesArePublic(String address) throws Exception {
        assertTrue(McpMetadataFetcher.isPublic(InetAddress.getByName(address)), address);
    }
}
