package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.equalTo;

/** Registrations, token requests and MCP calls are limited. */
@QuarkusTest
@TestProfile(RateLimitTest.Low.class)
class RateLimitTest {

    public static class Low implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("mcp.oauth.rate-limits.register-per-hour", "2", "mcp.oauth.rate-limits.token-per-minute", "3",
                    "mcp.oauth.rate-limits.mcp-per-minute", "2");
        }
    }

    @Test
    void tooManyRequestsAreRefused() {
        for (int i = 0; i < 2; i++) OAuth.register();
        OAuth.http().contentType("application/json").body(Map.of("redirect_uris", List.of(OAuth.REDIRECT)))
                .post("/oauth/register").then().statusCode(429).body("error", equalTo("too_many_requests"));

        for (int i = 0; i < 3; i++) {
            OAuth.http().contentType("application/x-www-form-urlencoded").formParam("client_id", "x").post("/oauth/token").then().statusCode(401);
        }
        OAuth.http().contentType("application/x-www-form-urlencoded").formParam("client_id", "x").post("/oauth/token").then().statusCode(429);

        String token = Mcp.connect("shop-a", "ann");
        Mcp.initialize(token).then().statusCode(200);
        Mcp.initialize(token).then().statusCode(200);
        Mcp.initialize(token).then().statusCode(429);
        // Another connection has its own count.
        Mcp.initialize(Mcp.connect("shop-a", "ann")).then().statusCode(200);
    }
}
