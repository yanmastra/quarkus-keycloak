package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Codes and refresh tokens work once, also when sent at the same moment; using one twice ends the connection. */
@QuarkusTest
class TokenTest {

    @AfterEach
    void switchOn() {
        given().queryParam("tenant", "shop-a").queryParam("on", true).post("/test/access");
    }

    @Test
    void anAppConnectsCallsRefreshesAndIsCutOffWhenAnOldRefreshTokenComesBack() {
        OAuth.Client client = OAuth.register();
        OAuth.Request request = new OAuth.Request(client);
        Response answer = OAuth.exchange(request, OAuth.code("ann", "shop-a", request, false));
        answer.then().statusCode(200).header("Cache-Control", "no-store")
                .body("token_type", equalTo("Bearer")).body("expires_in", equalTo(3600)).body("scope", equalTo("it:read"))
                .body("access_token", startsWith("ita_")).body("refresh_token", startsWith("itr_"));
        OAuth.Tokens first = OAuth.tokens(answer);
        assertTrue(Mcp.callOnce(first.access(), "whoami").contains("ann@shop-a [tenant] write=false app=Test agent"));

        OAuth.Tokens second = OAuth.tokens(OAuth.refresh(client, first.refresh()));
        assertNotEquals(first.access(), second.access());
        assertTrue(Mcp.callOnce(second.access(), "whoami").contains("ann@shop-a"));

        // The old refresh token again: somebody copied it. Everything of this connection stops.
        OAuth.refresh(client, first.refresh()).then().statusCode(400).body("error", equalTo("invalid_grant"));
        Mcp.initialize(second.access()).then().statusCode(401);
        OAuth.refresh(client, second.refresh()).then().statusCode(400).body("error", equalTo("invalid_grant"));
    }

    @Test
    void aCodeWorksOnceAndUsingItAgainEndsTheConnection() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        String code = OAuth.code("ann", "shop-a", request, false);
        OAuth.Tokens tokens = OAuth.tokens(OAuth.exchange(request, code));
        OAuth.exchange(request, code).then().statusCode(400).body("error", equalTo("invalid_grant"));
        Mcp.initialize(tokens.access()).then().statusCode(401);
    }

    @Test
    void simultaneousUsesOfOneCodeGiveOneSetOfTokens() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        String code = OAuth.code("ann", "shop-a", request, false);
        assertEquals(1, simultaneously(() -> OAuth.exchange(request, code).statusCode()));
    }

    @Test
    void simultaneousRefreshesGiveOneSetOfTokens() {
        OAuth.Client client = OAuth.register();
        OAuth.Tokens tokens = OAuth.connect(client, "ann", "shop-a");
        assertEquals(1, simultaneously(() -> OAuth.refresh(client, tokens.refresh()).statusCode()));
    }

    /** How many of 6 calls made at the same moment answered 200. */
    private static long simultaneously(java.util.function.Supplier<Integer> call) {
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Integer>> calls = IntStream.range(0, 6).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
            try {
                start.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return call.get();
        })).toList();
        start.countDown();
        return calls.stream().map(CompletableFuture::join).filter(status -> status == 200).count();
    }

    @Test
    void theCodeIsBoundToItsAppAddressAndVerifier() {
        OAuth.Request request = new OAuth.Request(OAuth.register());
        String code = OAuth.code("ann", "shop-a", request, false);
        OAuth.token(OAuth.register(), "grant_type", "authorization_code", "code", code, "redirect_uri", OAuth.REDIRECT,
                "code_verifier", request.verifier).then().statusCode(400).body("error", equalTo("invalid_grant"));
        OAuth.token(request.client, "grant_type", "authorization_code", "code", code, "redirect_uri", OAuth.REDIRECT + "x",
                "code_verifier", request.verifier).then().statusCode(400).body("error", equalTo("invalid_grant"));
        OAuth.token(request.client, "grant_type", "authorization_code", "code", code, "redirect_uri", OAuth.REDIRECT,
                "code_verifier", OAuth.random()).then().statusCode(400).body("error", equalTo("invalid_grant"));
        OAuth.token(request.client, "grant_type", "authorization_code", "code", code, "redirect_uri", OAuth.REDIRECT,
                "code_verifier", request.verifier, "resource", "https://other.example.com/mcp").then().statusCode(400).body("error", equalTo("invalid_target"));
        // Failed attempts don't use the code up.
        OAuth.tokens(OAuth.exchange(request, code));
    }

    @Test
    void appsWithASecretMustSendIt() {
        OAuth.Client basic = OAuth.register("client_secret_basic", "Basic app");
        assertTrue(basic.secret().startsWith("its_"));
        OAuth.connect(basic, "ann", "shop-a");

        OAuth.Client post = OAuth.register("client_secret_post", "Post app");
        OAuth.Request request = new OAuth.Request(post);
        String code = OAuth.code("ann", "shop-a", request, false);
        OAuth.http().contentType("application/x-www-form-urlencoded").formParam("client_id", post.id())
                .formParam("grant_type", "authorization_code").formParam("code", code).formParam("redirect_uri", OAuth.REDIRECT)
                .formParam("code_verifier", request.verifier).post("/oauth/token").then().statusCode(401).body("error", equalTo("invalid_client"));
        OAuth.http().contentType("application/x-www-form-urlencoded").formParam("client_id", post.id()).formParam("client_secret", "wrong")
                .formParam("grant_type", "authorization_code").formParam("code", code).formParam("redirect_uri", OAuth.REDIRECT)
                .formParam("code_verifier", request.verifier).post("/oauth/token").then().statusCode(401);
        OAuth.tokens(OAuth.http().contentType("application/x-www-form-urlencoded").formParam("client_id", post.id())
                .formParam("client_secret", post.secret()).formParam("grant_type", "authorization_code").formParam("code", code)
                .formParam("redirect_uri", OAuth.REDIRECT).formParam("code_verifier", request.verifier).post("/oauth/token"));

        OAuth.token(new OAuth.Client(basic.id(), "wrong"), "grant_type", "refresh_token", "refresh_token", "x")
                .then().statusCode(401).header("WWW-Authenticate", startsWith("Basic"));
    }

    @Test
    void badRequestsGetOAuthErrors() {
        OAuth.Client client = OAuth.register();
        OAuth.token(client, "grant_type", "password", "username", "a").then().statusCode(400).body("error", equalTo("unsupported_grant_type"));
        OAuth.token(client, "grant_type", "authorization_code").then().statusCode(400).body("error", equalTo("invalid_request"));
        OAuth.http().contentType("application/json").body("{}").post("/oauth/token").then().statusCode(400).body("error", equalTo("invalid_request"));
        OAuth.http().contentType("application/x-www-form-urlencoded").formParam("client_id", "unknown").formParam("grant_type", "refresh_token")
                .formParam("refresh_token", "x").post("/oauth/token").then().statusCode(401).body("error", equalTo("invalid_client"));
    }

    @Test
    void revokingAnAccessTokenEndsOnlyItAndARefreshTokenEndsTheConnection() {
        OAuth.Client client = OAuth.register();
        OAuth.Tokens first = OAuth.connect(client, "ann", "shop-a");
        OAuth.Tokens second = OAuth.tokens(OAuth.refresh(client, first.refresh()));

        OAuth.revoke(client, second.access()).then().statusCode(200);
        Mcp.initialize(second.access()).then().statusCode(401);
        OAuth.Tokens third = OAuth.tokens(OAuth.refresh(client, second.refresh()));

        // Another app can't end this one's tokens, and unknown tokens are answered the same way.
        OAuth.revoke(OAuth.register(), third.refresh()).then().statusCode(200);
        OAuth.revoke(client, "unknown").then().statusCode(200);
        Mcp.initialize(third.access()).then().statusCode(200);

        OAuth.revoke(client, third.refresh()).then().statusCode(200);
        Mcp.initialize(third.access()).then().statusCode(401);
        OAuth.refresh(client, third.refresh()).then().statusCode(400).body("error", equalTo("invalid_grant"));
    }

    @Test
    void switchedOffAccessStopsRefreshButKeepsTheConnection() {
        OAuth.Client client = OAuth.register();
        OAuth.Tokens tokens = OAuth.connect(client, "ann", "shop-a");
        given().queryParam("tenant", "shop-a").queryParam("on", false).post("/test/access");
        OAuth.refresh(client, tokens.refresh()).then().statusCode(400).body("error", equalTo("invalid_grant"))
                .body("error_description", equalTo("Agent access is turned off"));
        given().queryParam("tenant", "shop-a").queryParam("on", true).post("/test/access");
        OAuth.tokens(OAuth.refresh(client, tokens.refresh()));
    }

    @Test
    void aRefreshCanOnlyNarrowTheScope() {
        OAuth.Client client = OAuth.register();
        OAuth.Request request = new OAuth.Request(client).with("scope", "it:read it:write");
        OAuth.Tokens tokens = OAuth.tokens(OAuth.exchange(request, OAuth.code("ann", "shop-a", request, true)));
        assertEquals("it:read it:write", tokens.scope());
        assertTrue(Mcp.callOnce(tokens.access(), "whoami").contains("write=true"));

        OAuth.Tokens narrower = OAuth.tokens(OAuth.token(client, "grant_type", "refresh_token", "refresh_token", tokens.refresh(), "scope", "it:read"));
        assertEquals("it:read", narrower.scope());
        assertTrue(Mcp.callOnce(narrower.access(), "whoami").contains("write=false"));
        OAuth.token(client, "grant_type", "refresh_token", "refresh_token", narrower.refresh(), "scope", "it:read it:write")
                .then().statusCode(400).body("error", equalTo("invalid_scope"));
    }

    @Test
    void writeOnlyWhenTheUserTicksIt() {
        OAuth.Request request = new OAuth.Request(OAuth.register()).with("scope", "it:read it:write");
        OAuth.Tokens tokens = OAuth.tokens(OAuth.exchange(request, OAuth.code("ann", "shop-a", request, false)));
        assertEquals("it:read", tokens.scope());
    }

    @Test
    void theRefreshTokenIsNotShownToAnotherApp() {
        OAuth.Client client = OAuth.register();
        OAuth.Tokens tokens = OAuth.connect(client, "ann", "shop-a");
        OAuth.refresh(OAuth.register(), tokens.refresh()).then().statusCode(400).body("error", equalTo("invalid_grant")).body("access_token", nullValue());
        OAuth.tokens(OAuth.refresh(client, tokens.refresh()));
    }
}
