package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Access is decided again on every call. */
@QuarkusTest
class LiveAccessTest {

    @AfterEach
    void reset() {
        given().queryParam("tenant", "shop-a").queryParam("on", true).post("/test/access");
        given().queryParam("broken", false).post("/test/broken");
    }

    @Test
    void switchingAccessOffBlocksTheVeryNextCallOfThatTenantOnly() {
        String ann = Mcp.connect("shop-a", "ann");
        String bob = Mcp.connect("shop-b", "bob");
        String annSession = Mcp.openSession(ann);
        Mcp.call(ann, annSession, "whoami").then().statusCode(200);

        given().queryParam("tenant", "shop-a").queryParam("on", false).post("/test/access");
        Mcp.call(ann, annSession, "whoami").then().statusCode(403).body("error_description", equalTo("Agent access is turned off"));
        assertTrue(Mcp.callOnce(bob, "whoami").contains("bob@shop-b"));

        given().queryParam("tenant", "shop-a").queryParam("on", true).post("/test/access");
        Mcp.call(ann, annSession, "whoami").then().statusCode(200);
    }

    @Test
    void anotherUsersSessionIdDoesNotGiveTheirRights() {
        String annSession = Mcp.openSession(Mcp.connect("shop-a", "ann"));
        String answer = Mcp.call(Mcp.connect("shop-b", "bob"), annSession, "whoami").asString();
        assertTrue(!answer.contains("shop-a"), answer);
    }

    @Test
    void aFailureOnOurSideIsNotAnInvalidToken() {
        String ann = Mcp.connect("shop-a", "ann");
        given().queryParam("broken", true).post("/test/broken");
        Mcp.initialize(ann).then().statusCode(503).body(not(containsString("secret detail")));
    }
}
