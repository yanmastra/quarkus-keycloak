package io.yanmastra.authentication.it;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import jakarta.ws.rs.core.HttpHeaders;
import org.junit.jupiter.api.Test;

import java.net.HttpCookie;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Access and refresh tokens with the default lifetimes: cookies, rotation, logout and blocking. */
@QuarkusTest
class TokenRefreshTest {

    static Response login(String userId) {
        return given().accept(ContentType.JSON).queryParam("user", userId)
                .when().get("/authentication")
                .then().statusCode(200).extract().response();
    }

    static Map<String, HttpCookie> cookies(Response response) {
        Map<String, HttpCookie> cookies = new java.util.HashMap<>();
        for (String header : response.headers().getValues(HttpHeaders.SET_COOKIE)) {
            HttpCookie cookie = HttpCookie.parse("Set-Cookie: " + header).get(0);
            cookies.put(cookie.getName(), cookie);
        }
        return cookies;
    }

    static String pair(Map<String, HttpCookie> cookies, String name) {
        return name + "=" + cookies.get(name).getValue();
    }

    static Response refresh(String refreshToken, int status) {
        return given().contentType(ContentType.JSON).body(Map.of("refresh_token", refreshToken))
                .when().post("/authentication/refresh")
                .then().statusCode(status).extract().response();
    }

    static void getUser(String header, String value, int status) {
        given().header(header, value).when().get("/authentication/user").then().statusCode(status);
    }

    private static String uuid() {
        return UUID.randomUUID().toString();
    }

    @Test
    void loginSetsBothCookiesExpiringWithTheirTokens() {
        Map<String, HttpCookie> cookies = cookies(login(uuid()));

        long access = cookies.get("auth-identifier").getMaxAge();
        long refresh = cookies.get("auth-refresh").getMaxAge();
        assertTrue(access > 280 && access <= 300, "access cookie lives 5 minutes, was " + access);
        assertTrue(refresh > 10700 && refresh <= 10800, "refresh cookie lives 3 hours, was " + refresh);
        assertTrue(cookies.get("auth-identifier").isHttpOnly());
        assertTrue(cookies.get("auth-refresh").isHttpOnly());
    }

    @Test
    void aRefreshRotatesBothTokensAndTheOldRefreshTokenStillWorks() {
        String refreshToken = login(uuid()).jsonPath().getString("refresh_token");

        Response first = refresh(refreshToken, 200);
        Response second = refresh(refreshToken, 200);

        assertNotEquals(refreshToken, first.jsonPath().getString("refresh_token"));
        assertNotEquals(first.jsonPath().getString("refresh_token"), second.jsonPath().getString("refresh_token"));
        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + first.jsonPath().getString("access_token"), 200);
        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + second.jsonPath().getString("access_token"), 200);
    }

    @Test
    void theOneTokenCannotBeUsedAsTheOther() {
        Response login = login(uuid());

        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + login.jsonPath().getString("refresh_token"), 401);
        getUser(HttpHeaders.COOKIE, "auth-identifier=" + login.jsonPath().getString("refresh_token"), 401);
        refresh(login.jsonPath().getString("access_token"), 401);
    }

    @Test
    void aBrowserWithOnlyTheRefreshCookieIsRefreshedSilently() {
        Map<String, HttpCookie> cookies = cookies(login(uuid()));

        Response response = given().header(HttpHeaders.COOKIE, pair(cookies, "auth-refresh"))
                .when().get("/authentication/user")
                .then().statusCode(200).extract().response();

        Map<String, HttpCookie> renewed = cookies(response);
        assertNotEquals(cookies.get("auth-refresh").getValue(), renewed.get("auth-refresh").getValue());
        getUser(HttpHeaders.COOKIE, pair(renewed, "auth-identifier"), 200);
    }

    @Test
    void logoutStopsTheAccessAndTheRefreshTokenOfThatSessionOnly() {
        String userId = uuid();
        Response login = login(userId);
        Response otherSession = login(userId);
        Map<String, HttpCookie> cookies = cookies(login);

        Response logout = given().header(HttpHeaders.COOKIE, pair(cookies, "auth-identifier"))
                .when().post("/authentication/logout")
                .then().statusCode(204).extract().response();
        assertEquals(0, cookies(logout).get("auth-identifier").getMaxAge());
        assertEquals(0, cookies(logout).get("auth-refresh").getMaxAge());

        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + login.jsonPath().getString("access_token"), 401);
        refresh(login.jsonPath().getString("refresh_token"), 401);
        Response silent = given().header(HttpHeaders.COOKIE, pair(cookies, "auth-refresh"))
                .when().get("/authentication/user")
                .then().statusCode(401).extract().response();
        assertEquals(0, cookies(silent).get("auth-refresh").getMaxAge(), "a refused refresh cookie is cleared");

        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + otherSession.jsonPath().getString("access_token"), 200);
    }

    @Test
    void logoutAllStopsEverySessionButNotALaterLogin() throws InterruptedException {
        String userId = uuid();
        Response first = login(userId);
        Response second = login(userId);

        given().queryParam("userId", userId).when().post("/authentication/logout-all").then().statusCode(204);

        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + first.jsonPath().getString("access_token"), 401);
        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + second.jsonPath().getString("access_token"), 401);
        refresh(first.jsonPath().getString("refresh_token"), 401);

        // the login time is kept in seconds; long enough to survive a wall clock that steps back (WSL)
        Thread.sleep(6000);
        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + login(userId).jsonPath().getString("access_token"), 200);
    }

    @Test
    void aUserTheApplicationRefusesCannotRefresh() {
        String refreshToken = given().accept(ContentType.JSON).queryParam("user", "removed-" + uuid())
                .when().get("/authentication/login-without-hook")
                .then().statusCode(200).extract().jsonPath().getString("refresh_token");

        refresh(refreshToken, 401);
    }

    @Test
    void aSilentRefreshKeepsItsCookiesNextToTheOnesOfTheApplication() {
        Map<String, HttpCookie> cookies = cookies(login(uuid()));

        Response response = given().header(HttpHeaders.COOKIE, pair(cookies, "auth-refresh"))
                .when().get("/authentication/own-cookie")
                .then().statusCode(200).extract().response();

        assertTrue(cookies(response).keySet().containsAll(java.util.List.of("own", "auth-identifier", "auth-refresh")),
                "cookies were " + cookies(response).keySet());
    }

    @Test
    void aLogoutThatNeededARefreshStillClearsTheCookies() {
        Map<String, HttpCookie> cookies = cookies(login(uuid()));

        Response response = given().header(HttpHeaders.COOKIE, pair(cookies, "auth-refresh"))
                .when().post("/authentication/logout")
                .then().statusCode(204).extract().response();

        // the last Set-Cookie of a name is the one the browser keeps
        assertEquals(0, cookies(response).get("auth-identifier").getMaxAge());
        assertEquals(0, cookies(response).get("auth-refresh").getMaxAge());
        refresh(cookies.get("auth-refresh").getValue(), 401);
    }

    @Test
    void theHookAddsAuthorities() {
        given().header(HttpHeaders.AUTHORIZATION, "Bearer " + login("hooked-" + uuid()).jsonPath().getString("access_token"))
                .when().get("/authentication/resolved")
                .then().statusCode(200);
        given().header(HttpHeaders.AUTHORIZATION, "Bearer " + login(uuid()).jsonPath().getString("access_token"))
                .when().get("/authentication/resolved")
                .then().statusCode(403);
    }

    @Test
    void aLeftOverSessionCookieIsIgnored() {
        String accessToken = login(uuid()).jsonPath().getString("access_token");

        given().header(HttpHeaders.COOKIE, "auth-identifier=" + uuid())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .when().get("/authentication/user")
                .then().statusCode(200);
        getUser(HttpHeaders.COOKIE, "auth-identifier=" + uuid(), 401);
    }
}
