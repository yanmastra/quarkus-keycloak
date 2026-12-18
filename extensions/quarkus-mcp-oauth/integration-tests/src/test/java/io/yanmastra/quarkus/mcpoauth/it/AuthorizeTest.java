package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A bad app or return address never gets a redirect; the user decides, and only for their own tenants. */
@QuarkusTest
class AuthorizeTest {

    @AfterEach
    void switchOn() {
        given().queryParam("tenant", "shop-a").queryParam("on", true).post("/test/access");
    }

    @Test
    void unknownAppsAndReturnAddressesGetAPageNotARedirect() {
        String cookie = OAuth.login("ann");
        OAuth.Client client = OAuth.register();
        OAuth.authorize(cookie, new OAuth.Request(new OAuth.Client("itc_unknown", null))).then()
                .statusCode(400).header("Location", nullValue()).body(containsString("Unknown app"));
        OAuth.authorize(cookie, new OAuth.Request(client).with("redirect_uri", "https://evil.example.com/callback")).then()
                .statusCode(400).header("Location", nullValue());
        OAuth.authorize(cookie, new OAuth.Request(client).with("redirect_uri", null)).then()
                .statusCode(400).header("Location", nullValue());
        OAuth.authorize(cookie, new OAuth.Request(client).with("redirect_uri", OAuth.REDIRECT + "/more")).then()
                .statusCode(400).header("Location", nullValue());
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "response_type, token, unsupported_response_type",
            "code_challenge, -, invalid_request",
            "code_challenge, short, invalid_request",
            "code_challenge_method, plain, invalid_request",
            "code_challenge_method, -, invalid_request",
            "resource, https://other.example.com/mcp, invalid_target"})
    void otherMistakesGoBackToTheApp(String parameter, String value, String error) {
        OAuth.Request request = new OAuth.Request(OAuth.register()).with(parameter, value);
        Response answer = OAuth.authorize(OAuth.login("ann"), request);
        answer.then().statusCode(302).header("Location", startsWith(OAuth.REDIRECT + "?error=" + error));
        Map<String, String> query = OAuth.query(answer.header("Location"));
        assertEquals(request.params.get("state"), query.get("state"));
        assertEquals(OAuth.BASE, query.get("iss"));
    }

    @Test
    void visitorsLogInFirstAndComeBack() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        String location = OAuth.authorize(null, request).then().statusCode(302).extract().header("Location");
        assertTrue(location.startsWith("/login?redirect=%2Foauth%2Fauthorize%3F"), location);
        assertTrue(location.contains("code_challenge%3D" + request.params.get("code_challenge")), location);
    }

    @Test
    void theConsentPageNamesTheAppAndWhoGetsTheAccessAndCantBeFramed() {
        OAuth.Client client = OAuth.register("none", "<b>Evil</b> agent");
        // Offered also when the app didn't ask for it, and never ticked in advance.
        OAuth.authorize(OAuth.login("ann"), new OAuth.Request(client)).then().statusCode(200)
                .body(containsString("name=\"write\" value=\"on\">"))
                .header("X-Frame-Options", "DENY")
                .header("Content-Security-Policy", containsString("frame-ancestors 'none'"))
                .header("Cache-Control", "no-store")
                .body(containsString("&lt;b&gt;Evil&lt;/b&gt; agent"))
                .body(not(containsString("<b>Evil</b>")))
                .body(containsString("agent.example.org"))
                .body(containsString("Shop shop-a"))
                .body(containsString("Make changes"));
    }

    @Test
    void denyingGoesBackWithAccessDenied() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        String cookie = OAuth.login("ann");
        Response answer = OAuth.decide(cookie, OAuth.requestToken(OAuth.authorize(cookie, request)), "shop-a", "deny", false);
        Map<String, String> query = OAuth.query(answer.then().statusCode(302).extract().header("Location"));
        assertEquals("access_denied", query.get("error"));
        assertEquals(request.params.get("state"), query.get("state"));
    }

    @Test
    void aUserWithSeveralTenantsChoosesOne() {
        OAuth.Client client = OAuth.register();
        OAuth.Request request = new OAuth.Request(client);
        String cookie = OAuth.login("multi");
        Response page = OAuth.authorize(cookie, request);
        page.then().statusCode(200).body(containsString("Shop shop-a")).body(containsString("Shop shop-b"));
        Response answer = OAuth.decide(cookie, OAuth.requestToken(page), "shop-b", "allow", false);
        String code = OAuth.query(answer.header("Location")).get("code");
        assertTrue(Mcp.callOnce(OAuth.tokens(OAuth.exchange(request, code)).access(), "whoami").contains("multi@shop-b"));
    }

    @Test
    void aTenantThatIsntTheUsersIsRefused() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        String cookie = OAuth.login("ann");
        OAuth.decide(cookie, OAuth.requestToken(OAuth.authorize(cookie, request)), "shop-b", "allow", false).then()
                .statusCode(403).header("Location", nullValue());
    }

    @Test
    void theFormOnlyWorksForTheUserWhoOpenedItAndUnchanged() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        String token = OAuth.requestToken(OAuth.authorize(OAuth.login("ann"), request));
        OAuth.decide(OAuth.login("bob"), token, "shop-a", "allow", false).then().statusCode(403).header("Location", nullValue());
        OAuth.decide(OAuth.login("ann"), token.substring(0, token.length() - 2) + "xx", "shop-a", "allow", false).then()
                .statusCode(400).header("Location", nullValue());
        String[] parts = token.split("\\.");
        OAuth.decide(OAuth.login("ann"), parts[0] + "e30." + parts[1], "shop-a", "allow", false).then().statusCode(400);
        OAuth.http().contentType("application/x-www-form-urlencoded").formParam("request_token", token).formParam("decision", "allow")
                .formParam("tenant", "shop-a").post("/oauth/authorize/decision").then().statusCode(403);
        OAuth.decide(OAuth.login("ann"), token, "shop-a", "allow", false).then().statusCode(302);
    }

    @Test
    void anotherSiteCantSendTheForm() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        String cookie = OAuth.login("ann");
        String token = OAuth.requestToken(OAuth.authorize(cookie, request));
        OAuth.http().header("Cookie", cookie).header("Origin", "https://evil.example.com").contentType("application/x-www-form-urlencoded")
                .formParam("request_token", token).formParam("decision", "allow").formParam("tenant", "shop-a")
                .post("/oauth/authorize/decision").then().statusCode(403).header("Location", nullValue());
    }

    @Test
    void usersWithoutTenantsAndSwitchedOffTenantsGetAnExplanation() {
        OAuth.authorize(OAuth.login("nobody"), new OAuth.Request(OAuth.register())).then().statusCode(403)
                .body(containsString("can&#39;t connect AI apps to Test Shop"));

        OAuth.Request request = new OAuth.Request(OAuth.register());
        String cookie = OAuth.login("ann");
        String token = OAuth.requestToken(OAuth.authorize(cookie, request));
        given().queryParam("tenant", "shop-a").queryParam("on", false).post("/test/access");
        OAuth.authorize(cookie, request).then().statusCode(403).body(containsString("Agent access is turned off"))
                .body(containsString("/settings/agent-access"));
        // Also a form opened before it was switched off.
        OAuth.decide(cookie, token, "shop-a", "allow", false).then().statusCode(403).header("Location", nullValue());
    }

    @Test
    void consentHappensOnTheOnePublicAddress() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        OAuth.http().header("Host", "other.example.net").queryParams(request.params).get("/oauth/authorize").then()
                .statusCode(302).header("Location", startsWith(OAuth.BASE + "/oauth/authorize?"));
    }

    @Test
    void aLoopbackAppMayUseAnyPort() {
        OAuth.Client client = OAuth.register("none", "CLI", "http://127.0.0.1/callback");
        OAuth.Request request = new OAuth.Request(client).with("redirect_uri", "http://127.0.0.1:53682/callback");
        OAuth.authorize(OAuth.login("ann"), request).then().statusCode(200);
        OAuth.authorize(OAuth.login("ann"), request.with("redirect_uri", "http://127.0.0.1:53682/other")).then().statusCode(400);
    }

    @Test
    void repeatedParametersAreRefused() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        OAuth.http().header("Cookie", OAuth.login("ann")).queryParams(request.params).queryParam("redirect_uri", "https://evil.example.com/cb")
                .get("/oauth/authorize").then().statusCode(400).header("Location", nullValue());
    }

    @Test
    void theResourceIsOptionalBecauseThereIsOnlyOne() {
        OAuth.Request request = new OAuth.Request(OAuth.register()).with("resource", null);
        OAuth.tokens(OAuth.exchange(request, OAuth.code("ann", "shop-a", request, false)));
    }

    @Test
    void theStateIsOptional() {
        OAuth.Request request = new OAuth.Request(OAuth.register()).with("state", null);
        String code = OAuth.code("ann", "shop-a", request, false);
        OAuth.tokens(OAuth.exchange(request, code));
    }
}
