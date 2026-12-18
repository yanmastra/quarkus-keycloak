package io.yanmastra.quarkus.mcpoauth.it;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

import static io.restassured.RestAssured.given;

/** A minimal MCP client. */
final class Mcp {

    static final String INITIALIZE = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""";

    private Mcp() {
    }

    static String connect(String tenant, String user, String... more) {
        RequestSpecification request = given().queryParam("tenant", tenant).queryParam("user", user);
        for (int i = 0; i < more.length; i += 2) request.queryParam(more[i], more[i + 1]);
        return request.post("/test/connect").then().statusCode(200).extract().asString();
    }

    static RequestSpecification request() {
        return given().redirects().follow(false).contentType(ContentType.JSON).accept("application/json, text/event-stream");
    }

    static RequestSpecification request(String token) {
        return request().header("Authorization", "Bearer " + token);
    }

    static Response initialize(String token) {
        return request(token).body(INITIALIZE).post("/mcp");
    }

    static String openSession(String token) {
        String session = initialize(token).then().statusCode(200).extract().header("Mcp-Session-Id");
        request(token).header("Mcp-Session-Id", session).body("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").post("/mcp");
        return session;
    }

    static Response call(String token, String session, String tool) {
        return request(token).header("Mcp-Session-Id", session)
                .body("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":{}}}")
                .post("/mcp");
    }

    static String callOnce(String token, String tool) {
        return call(token, openSession(token), tool).then().statusCode(200).extract().asString();
    }
}
