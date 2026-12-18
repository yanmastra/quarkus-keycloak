package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.Map;

@QuarkusTest
@TestProfile(SwitchedOffTest.Off.class)
class SwitchedOffTest {

    public static class Off implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("mcp.oauth.enabled", "false");
        }
    }

    @Test
    void theEndpointIsGoneEvenWithAValidToken() {
        Mcp.request().body(Mcp.INITIALIZE).post("/mcp").then().statusCode(404);
        Mcp.initialize(Mcp.connect("shop-a", "ann")).then().statusCode(404);
    }
}
