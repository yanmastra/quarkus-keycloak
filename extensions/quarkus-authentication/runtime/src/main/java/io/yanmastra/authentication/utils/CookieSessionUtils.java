package io.yanmastra.authentication.utils;

import io.vertx.ext.web.RoutingContext;
import io.yanmastra.authentication.security.AuthenticationService;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.StringUtils;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * The browser side of a login: the access token and the refresh token, each in an HttpOnly cookie that expires when
 * its token does.
 */
public class CookieSessionUtils {
    /** Cookie holding the access token. */
    public static final String AUTH_IDENTIFIER = "auth-identifier";
    /** Cookie holding the refresh token. */
    public static final String REFRESH_IDENTIFIER = "auth-refresh";
    public static final String TIMEZONE = "timezone";
    /** Browsers silently drop a cookie beyond about this many bytes. */
    private static final int MAX_COOKIE_BYTES = 4096;

    private static final Logger log = Logger.getLogger(CookieSessionUtils.class);

    /** @param authResponse what {@code AuthenticationService.createAccessToken} returned */
    public static NewCookie[] createSessionCookies(Map<String, Object> authResponse) {
        return new NewCookie[]{
                cookie(AUTH_IDENTIFIER, authResponse, AuthenticationService.keyAccessToken, AuthenticationService.keyExpiredAt),
                cookie(REFRESH_IDENTIFIER, authResponse, AuthenticationService.keyRefreshToken, AuthenticationService.keyRefreshExpiredAt)
        };
    }

    /** Adds both login cookies to {@code responseBuilder}. */
    public static Response.ResponseBuilder createSessionCookie(Map<String, Object> authResponse, Response.ResponseBuilder responseBuilder) {
        return responseBuilder.cookie(createSessionCookies(authResponse));
    }

    /** Cookies that delete both login cookies in the browser. */
    public static NewCookie[] removalCookies() {
        return new NewCookie[]{removal(AUTH_IDENTIFIER), removal(REFRESH_IDENTIFIER)};
    }

    public static Response.ResponseBuilder removeSessionCookies(Response.ResponseBuilder responseBuilder) {
        return responseBuilder.cookie(removalCookies());
    }

    /** Sets the login cookies on a response outside JAX-RS, e.g. during authentication. */
    public static void addCookies(RoutingContext context, NewCookie[] cookies) {
        for (NewCookie cookie : cookies) {
            context.response().headers().add(HttpHeaders.SET_COOKIE, headerValue(cookie));
        }
    }

    private static String headerValue(NewCookie cookie) {
        return cookie.getName() + '=' + cookie.getValue() + ";Path=/;Max-Age=" + cookie.getMaxAge() + ";HttpOnly;Secure;SameSite=Lax";
    }

    private static NewCookie cookie(String name, Map<String, Object> authResponse, String tokenKey, String expiryKey) {
        String token = (String) authResponse.get(tokenKey);
        Instant expiredAt = ((ZonedDateTime) authResponse.get(expiryKey)).toInstant();
        if (name.length() + token.length() > MAX_COOKIE_BYTES) {
            log.warnf("Cookie '%s' is %d bytes; browsers drop cookies above %d, so the login will not work",
                    name, name.length() + token.length(), MAX_COOKIE_BYTES);
        }
        long maxAge = Math.max(0, Duration.between(Instant.now(), expiredAt).toSeconds());
        return base(name, token).maxAge((int) maxAge).expiry(Date.from(expiredAt)).build();
    }

    private static NewCookie removal(String name) {
        return base(name, "").maxAge(0).expiry(Date.from(Instant.EPOCH)).build();
    }

    private static NewCookie.Builder base(String name, String value) {
        return new NewCookie.Builder(name)
                .value(value)
                .path("/")
                .httpOnly(true)
                .secure(true)
                .sameSite(NewCookie.SameSite.LAX);
    }

    public static Map<String, String> getCookieFromHeader(RoutingContext context) {
        String rawCookie = context.request().getHeader(HttpHeaders.COOKIE);
        if (StringUtils.isBlank(rawCookie)) return null;

        Map<String, String> cookies = new HashMap<>();
        for (String cookie : rawCookie.split(";")) {
            String[] cookieParts = cookie.trim().replace(" ", "").split("=", 2);
            if (cookieParts.length == 2) {
                cookies.put(cookieParts[0], cookieParts[1]);
            }
        }
        return cookies;
    }
}
