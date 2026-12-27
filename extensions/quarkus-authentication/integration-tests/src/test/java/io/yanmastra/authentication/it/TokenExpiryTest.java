package io.yanmastra.authentication.it;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.smallrye.jwt.build.Jwt;
import io.smallrye.jwt.build.JwtClaimsBuilder;
import jakarta.ws.rs.core.HttpHeaders;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.Test;

import java.net.HttpCookie;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static io.yanmastra.authentication.it.TokenRefreshTest.cookies;
import static io.yanmastra.authentication.it.TokenRefreshTest.getUser;
import static io.yanmastra.authentication.it.TokenRefreshTest.login;
import static io.yanmastra.authentication.it.TokenRefreshTest.pair;
import static io.yanmastra.authentication.it.TokenRefreshTest.refresh;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Expiry and the maximum lifetime of a login. The tokens are signed here with times in the past, so the tests do not
 * wait and do not depend on a steady wall clock.
 */
@QuarkusTest
class TokenExpiryTest {

    private static final Instant NOW = Instant.now();

    private static String sign(JwtClaimsBuilder claims) {
        String secret = ConfigProvider.getConfig().getValue("security.jwt.token.encryption.secret", String.class);
        return claims.jws().innerSign().encryptWithSecret(secret);
    }

    private static JwtClaimsBuilder claims(Instant loggedInAt, Instant expiresAt) {
        return Jwt.claims()
                .subject(UUID.randomUUID().toString())
                .issuer("http://localhost:4000")
                .claim("sid", UUID.randomUUID().toString())
                .claim("auth_time", loggedInAt.getEpochSecond())
                .expiresAt(expiresAt);
    }

    private static String accessToken(Instant loggedInAt, Instant expiresAt) {
        return sign(claims(loggedInAt, expiresAt).claim("permissions", Set.of("view_all")));
    }

    private static String refreshToken(Instant loggedInAt, Instant expiresAt) {
        return sign(claims(loggedInAt, expiresAt).claim("token_use", "refresh"));
    }

    @Test
    void anExpiredAccessTokenIsRefreshedForABrowserAndRefusedForAnApiClient() {
        Map<String, HttpCookie> cookies = cookies(login(UUID.randomUUID().toString()));
        String expired = accessToken(NOW.minus(Duration.ofMinutes(10)), NOW.minus(Duration.ofMinutes(5)));

        getUser(HttpHeaders.AUTHORIZATION, "Bearer " + expired, 401);

        Response response = given()
                .header(HttpHeaders.COOKIE, "auth-identifier=" + expired + "; " + pair(cookies, "auth-refresh"))
                .when().get("/authentication/user")
                .then().statusCode(200).extract().response();
        assertNotEquals(expired, cookies(response).get("auth-identifier").getValue());
    }

    @Test
    void anExpiredRefreshTokenIsRefused() {
        refresh(refreshToken(NOW.minus(Duration.ofHours(4)), NOW.minus(Duration.ofHours(1))), 401);
    }

    @Test
    void aLoginOlderThanTheMaximumLifetimeCannotBeRefreshed() {
        refresh(refreshToken(NOW.minus(Duration.ofDays(8)), NOW.plus(Duration.ofHours(1))), 401);
    }

    @Test
    void theLastRefreshOfALoginIsCutToItsEnd() {
        String almostOver = refreshToken(NOW.minus(Duration.ofDays(7)).plus(Duration.ofMinutes(1)), NOW.plus(Duration.ofHours(1)));

        Response response = given().header(HttpHeaders.COOKIE, "auth-refresh=" + almostOver)
                .when().get("/authentication/user")
                .then().statusCode(200).extract().response();

        for (String cookie : new String[]{"auth-identifier", "auth-refresh"}) {
            long maxAge = cookies(response).get(cookie).getMaxAge();
            assertTrue(maxAge <= 70, cookie + " ends with the login, was " + maxAge);
        }
    }
}
