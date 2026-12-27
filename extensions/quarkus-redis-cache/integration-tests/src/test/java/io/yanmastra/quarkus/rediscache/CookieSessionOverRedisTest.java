package io.yanmastra.quarkus.rediscache;

import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.HttpHeaders;
import org.junit.jupiter.api.Test;

import java.net.HttpCookie;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The real client of the cache: the blocked sessions of quarkus-authentication. Authentication runs on the event loop, so a
 * cookie request that succeeds here proves the cache is read without blocking it.
 */
@QuarkusTest
class CookieSessionOverRedisTest {

    @Inject
    RedisDataSource redis;
    @Inject
    RedisCacheConfig config;

    private static String cookieOf(Response response) {
        return response.headers().getValues(HttpHeaders.SET_COOKIE).stream()
                .flatMap(header -> HttpCookie.parse("Set-Cookie: " + header).stream())
                .filter(cookie -> cookie.getName().equals("auth-identifier"))
                .map(cookie -> cookie.getName() + "=" + cookie.getValue())
                .findFirst().orElseThrow();
    }

    @Test
    void cookieLoginOfABlockingEndpointAuthenticatesWithRedis() {
        Response login = given().accept(ContentType.JSON).when().get("/session/login").then().statusCode(200).extract().response();

        given().header(HttpHeaders.COOKIE, cookieOf(login))
                .when().get("/session/me")
                .then().statusCode(200);

    }

    @Test
    void cookieLoginOfAReactiveEndpointAuthenticatesWithRedis() {
        Response login = given().accept(ContentType.JSON).when().get("/session/login-async").then().statusCode(200).extract().response();

        given().header(HttpHeaders.COOKIE, cookieOf(login))
                .when().get("/session/me")
                .then().statusCode(200);
    }

    @Test
    void bearerTokenStillWorks() {
        Response login = given().accept(ContentType.JSON).when().get("/session/login").then().statusCode(200).extract().response();

        given().header(HttpHeaders.AUTHORIZATION, "Bearer " + login.jsonPath().getString("access_token"))
                .when().get("/session/me")
                .then().statusCode(200);
    }

    @Test
    void aLoggedOutSessionIsKeptInRedisAndRefused() {
        Response login = given().accept(ContentType.JSON).when().get("/session/login").then().statusCode(200).extract().response();
        String cookie = cookieOf(login);
        given().header(HttpHeaders.COOKIE, cookie).when().get("/session/me").then().statusCode(200);

        given().header(HttpHeaders.COOKIE, cookie).when().post("/session/logout").then().statusCode(204);

        assertFalse(redis.hash(String.class).hgetall(config.keyPrefix() + ":suspended-tokens").isEmpty(),
                "the blocked session must be stored in Redis");
        given().header(HttpHeaders.COOKIE, cookie).when().get("/session/me").then().statusCode(401);
        given().header(HttpHeaders.AUTHORIZATION, "Bearer " + login.jsonPath().getString("access_token"))
                .when().get("/session/me")
                .then().statusCode(401);
    }
}
