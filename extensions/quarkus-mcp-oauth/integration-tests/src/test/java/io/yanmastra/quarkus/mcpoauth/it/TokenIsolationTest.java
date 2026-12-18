package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The web login and agent tokens don't open each other's doors. */
@QuarkusTest
class TokenIsolationTest {

    private static final String CHALLENGE = "Bearer resource_metadata=\"https://app.example.com/.well-known/oauth-protected-resource\", scope=\"it:read it:write\"";

    @Test
    void withoutATokenTheAnswerIsARealChallengeAndNotTheLoginPage() {
        Mcp.request().body(Mcp.INITIALIZE).post("/mcp").then()
                .statusCode(401).header("WWW-Authenticate", CHALLENGE).header("Location", nullValue());
    }

    @Test
    void anAgentActsAsItsUserInsideItsTenant() {
        String token = Mcp.connect("shop-a", "ann");
        String answer = Mcp.callOnce(token, "whoami");
        assertTrue(answer.contains("ann@shop-a [tenant] write=false app=Test app"), answer);
        assertFalse(answer.contains(token), "the principal must not contain the token");
    }

    @Test
    void rolesOnToolsAreChecked() {
        String token = Mcp.connect("shop-a", "ann");
        assertTrue(Mcp.callOnce(token, "tenant").contains("tenant ok"));
        assertFalse(Mcp.call(token, Mcp.openSession(token), "staff").asString().contains("staff secret"));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "it:read it:write, -, true",
            "it:read it:write, it:read, false",
            "it:read, it:read it:write, false",
            "it:read, -, false"})
    void writingNeedsTheScopeOnBothTheConnectionAndTheToken(String scope, String tokenScope, boolean write) {
        String token = tokenScope == null ? Mcp.connect("shop-a", "ann", "scope", scope)
                : Mcp.connect("shop-a", "ann", "scope", scope, "tokenScope", tokenScope);
        assertTrue(Mcp.callOnce(token, "whoami").contains("write=" + write));
    }

    @ParameterizedTest
    @ValueSource(strings = {"token-expired", "token-revoked", "connection-expired", "connection-revoked"})
    void endedTokensAreRefused(String state) {
        Mcp.initialize(Mcp.connect("shop-a", "ann", "state", state)).then()
                .statusCode(401).header("WWW-Authenticate", containsString("error=\"invalid_token\"")).body("error", equalTo("invalid_token"));
    }

    @Test
    void aRefreshTokenOrATokenWithoutReadScopeIsNotAnAccessToken() {
        Mcp.initialize(Mcp.connect("shop-a", "ann", "type", "REFRESH")).then().statusCode(401);
        Mcp.initialize(Mcp.connect("shop-a", "ann", "scope", "it:write")).then().statusCode(401);
    }

    @Test
    void theTokenOnlyCountsInTheHeader() {
        String token = Mcp.connect("shop-a", "ann");
        Mcp.request().queryParam("access_token", token).body(Mcp.INITIALIZE).post("/mcp").then().statusCode(401);
        Mcp.request().header("Authorization", token).body(Mcp.INITIALIZE).post("/mcp").then().statusCode(401);
    }

    @Test
    void theWebLoginDoesNotOpenMcp() {
        Response login = given().post("/test/web-login");
        // Sent by hand, because the test client keeps a secure cookie away from http.
        String cookie = "auth-identifier=" + login.then().statusCode(200).extract().cookie("auth-identifier");
        String webToken = login.path("access_token");

        given().redirects().follow(false).header("Cookie", cookie).get("/web/me").then().statusCode(200).body(containsString("web-user"));
        given().redirects().follow(false).header("Authorization", "Bearer " + webToken).get("/web/me").then().statusCode(200);

        Mcp.request().header("Cookie", cookie).body(Mcp.INITIALIZE).post("/mcp").then().statusCode(401);
        Mcp.initialize(webToken).then().statusCode(401);
        // With both, the agent's token decides.
        Mcp.request(Mcp.connect("shop-b", "bob")).header("Cookie", cookie).body(Mcp.INITIALIZE).post("/mcp").then().statusCode(200);
    }

    @Test
    void anAgentTokenDoesNotOpenTheWebPages() {
        given().redirects().follow(false).header("Authorization", "Bearer " + Mcp.connect("shop-a", "ann"))
                .get("/web/me").then().statusCode(401).body(not(containsString("web page of")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/mcp/", "/mcp/sse", "/mcp/messages/abc", "//mcp", "/./mcp", "/x/../mcp", "/%6dcp", "/mcp/%73se", "/second-mcp", "/second-mcp/sse"})
    void everyWayToReachAnMcpServerIsClosed(String path) {
        Mcp.request().urlEncodingEnabled(false).body(Mcp.INITIALIZE).post(path).then().statusCode(401).header("WWW-Authenticate", CHALLENGE);
        Mcp.request().urlEncodingEnabled(false).get(path).then().statusCode(401);
    }

    @Test
    void similarPathsStayWithTheWebLogin() {
        given().redirects().follow(false).get("/mcpx").then().statusCode(not(401));
    }
}
