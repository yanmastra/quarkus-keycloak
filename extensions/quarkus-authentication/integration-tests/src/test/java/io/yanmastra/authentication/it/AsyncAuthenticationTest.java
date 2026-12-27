package io.yanmastra.authentication.it;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import jakarta.ws.rs.core.HttpHeaders;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;

/** The same session flows as the blocking API, driven through reactive (Uni) endpoints on the event loop. */
@QuarkusTest
class AsyncAuthenticationTest {

    private Response login() {
        return given().accept(ContentType.JSON)
                .when().get("/authentication/async")
                .then().statusCode(200).extract().response();
    }

    private String cookieOf(Response response) {
        return TokenRefreshTest.pair(TokenRefreshTest.cookies(response), "auth-identifier");
    }

    @Test
    void tokenCreatedAsyncAuthenticatesWithTheBearerToken() {
        String accessToken = login().jsonPath().getString("access_token");

        given().header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .when().get("/authentication/user")
                .then().statusCode(200);
    }

    @Test
    void cookieCreatedAsyncAuthenticatesTheNextRequest() {
        String cookie = cookieOf(login());

        given().header(HttpHeaders.COOKIE, cookie)
                .when().get("/authentication/user")
                .then().statusCode(200);
    }

    @Test
    void refreshTokenGivesANewWorkingAccessTokenAsync() {
        Response first = login();
        String refreshToken = first.jsonPath().getString("refresh_token");

        Response refreshed = given().contentType(ContentType.JSON).body(Map.of("refresh_token", refreshToken))
                .when().post("/authentication/async/refresh")
                .then().statusCode(200).extract().response();

        given().header(HttpHeaders.AUTHORIZATION, "Bearer " + refreshed.jsonPath().getString("access_token"))
                .when().get("/authentication/user")
                .then().statusCode(200);
    }

    @Test
    void asyncLogoutStopsTheSession() {
        Response login = login();
        String refreshToken = login.jsonPath().getString("refresh_token");
        Map<String, String> body = Map.of("refresh_token", refreshToken);

        given().contentType(ContentType.JSON).body(body)
                .when().post("/authentication/async/logout")
                .then().statusCode(204);
        given().header(HttpHeaders.AUTHORIZATION, "Bearer " + login.jsonPath().getString("access_token"))
                .when().get("/authentication/user")
                .then().statusCode(401);
        given().contentType(ContentType.JSON).body(body)
                .when().post("/authentication/async/refresh")
                .then().statusCode(401);
    }
}
