package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** An application may check logins only when a page needs one, and may have its own root path. */
@QuarkusTest
@TestProfile(LazyLoginTest.Lazy.class)
class LazyLoginTest {

    public static class Lazy implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("quarkus.http.auth.proactive", "false", "quarkus.http.root-path", "/base");
        }
    }

    @Test
    void theEndpointIsStillClosed() {
        // The test client adds the root path by itself.
        Mcp.request().body(Mcp.INITIALIZE).post("/mcp").then().statusCode(401);
        Mcp.request().get("/mcp/sse").then().statusCode(401);
        assertTrue(Mcp.callOnce(Mcp.connect("shop-a", "ann"), "whoami").contains("ann@shop-a"));
    }
}
