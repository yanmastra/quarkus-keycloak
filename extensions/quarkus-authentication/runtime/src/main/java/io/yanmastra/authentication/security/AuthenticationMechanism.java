package io.yanmastra.authentication.security;

import jakarta.ws.rs.NotAuthorizedException;
import org.jose4j.jwt.consumer.InvalidJwtException;
import java.util.concurrent.CompletionException;

import io.netty.handler.codec.http.HttpResponseStatus;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.security.identity.request.TokenAuthenticationRequest;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.smallrye.jwt.auth.principal.JWTParser;
import io.smallrye.mutiny.Uni;
import io.vertx.ext.web.RoutingContext;
import io.yanmastra.authentication.service.SecurityLifeCycleService;
import io.yanmastra.authentication.utils.CookieSessionUtils;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.HttpHeaders;
import org.apache.commons.lang3.StringUtils;
import org.jboss.logging.Logger;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static io.yanmastra.authentication.utils.CookieSessionUtils.TIMEZONE;

public class AuthenticationMechanism implements HttpAuthenticationMechanism {

    @Inject
    JWTParser jwtParser;
    @Inject
    Logger log;

    @Inject
    Instance<SecurityLifeCycleService> securityLifeCycleService;
    @Inject
    Instance<AuthenticationService> authenticationService;

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext authContext, IdentityProviderManager identityProviderManager) {
        if (!(authContext.get(HttpAuthenticationMechanism.class.getName()) instanceof AuthenticationMechanism)) {
            authContext.put(HttpAuthenticationMechanism.class.getName(), this);
        }

        if (isSkipAuthorisation(authContext)) {
            return Uni.createFrom().nullItem();
        }

        Map<String, String> cookies = CookieSessionUtils.getCookieFromHeader(authContext);
        String accessCookie = cookies == null ? null : cookies.get(CookieSessionUtils.AUTH_IDENTIFIER);
        String refreshCookie = cookies == null ? null : cookies.get(CookieSessionUtils.REFRESH_IDENTIFIER);
        // a value that is not a JWT (e.g. a session id left by an older version) is no access token
        if (accessCookie != null && accessCookie.indexOf('.') < 0) accessCookie = null;

        if (StringUtils.isNotBlank(accessCookie)) {
            return authenticateWithToken(accessCookie, true, refreshCookie, authContext, identityProviderManager);
        }
        String headerToken = getTokenFromHeader(authContext);
        if (StringUtils.isNotBlank(headerToken)) {
            return authenticateWithToken(headerToken, false, null, authContext, identityProviderManager);
        }
        // the access cookie expires together with its token, so only the refresh cookie is left
        if (StringUtils.isNotBlank(refreshCookie)) {
            return refresh(refreshCookie, authContext, identityProviderManager);
        }
        return anonymous();
    }

    private Uni<SecurityIdentity> authenticateWithToken(String token, boolean fromCookie, String refreshCookie,
                                                        RoutingContext authContext, IdentityProviderManager identityProviderManager) {
        UserPrincipal principal;
        try {
            principal = (UserPrincipal) jwtParser.parse(token);
        } catch (Exception e) {
            if (fromCookie && StringUtils.isNotBlank(refreshCookie) && isExpired(e)) {
                return refresh(refreshCookie, authContext, identityProviderManager);
            }
            if (isExpired(e)) log.debug(e.getMessage(), e);
            else log.error(e.getMessage(), e);
            return anonymous();
        }

        // A header token is checked by SuspendedSessionAugmentor, which also covers other mechanisms
        if (!fromCookie) return identityOf(principal, authContext, identityProviderManager);

        // Checked here too, so that a logged out browser gets its cookies cleared and can open the login page. This
        // may run on the event loop, so the list is read without blocking. When it cannot be read the request is not
        // authenticated; the cookies are kept, so the login works again once the cache is back.
        return SuspendedSessions.isBlockedAsync(principal.getUserId(), principal.getSessionState(), principal.getAuthTime())
                .onFailure().invoke(e -> log.error("Could not read the blocked sessions from the cache, refusing the request: " + e.getMessage(), e))
                .onFailure().recoverWithItem((Boolean) null)
                .chain(blocked -> {
                    if (blocked == null) return anonymous();
                    if (blocked) {
                        CookieSessionUtils.addCookies(authContext, CookieSessionUtils.removalCookies());
                        return anonymous();
                    }
                    return identityOf(principal, authContext, identityProviderManager);
                });
    }

    /**
     * The silent refresh of a browser: the request goes on with a new access token and the response carries the new
     * cookies. It runs on a worker thread, because it reads the user.
     */
    private Uni<SecurityIdentity> refresh(String refreshToken, RoutingContext authContext, IdentityProviderManager identityProviderManager) {
        if (authenticationService.isUnsatisfied()) return anonymous();

        return Uni.createFrom()
                .completionStage(() -> authContext.vertx()
                        .executeBlocking(() -> authenticationService.get().createAccessToken(refreshToken), false)
                        .toCompletionStage())
                .onItemOrFailure().transformToUni((tokens, failure) -> {
                    if (failure != null) {
                        Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
                        if (cause instanceof AuthenticationService.BlockedSessionsUnavailableException) {
                            log.debug("Refresh refused: " + cause.getMessage());
                        } else if (cause instanceof NotAuthorizedException) {
                            log.debug("Refresh refused: " + cause.getMessage());
                            CookieSessionUtils.addCookies(authContext, CookieSessionUtils.removalCookies());
                        } else {
                            log.error("Could not refresh the login: " + cause.getMessage(), cause);
                        }
                        return anonymous();
                    }
                    try {
                        UserPrincipal principal = (UserPrincipal) jwtParser.parse((String) tokens.get(AuthenticationService.keyAccessToken));
                        CookieSessionUtils.addCookies(authContext, CookieSessionUtils.createSessionCookies(tokens));
                        return identityOf(principal, authContext, identityProviderManager);
                    } catch (Exception e) {
                        log.error(e.getMessage(), e);
                        return anonymous();
                    }
                });
    }

    private Uni<SecurityIdentity> identityOf(UserPrincipal principal, RoutingContext authContext, IdentityProviderManager identityProviderManager) {
        principal.setTimezone(getTimezoneFromCookie(authContext));
        TokenAuthenticationRequest request = new TokenAuthenticationRequest(principal.getCredential());
        return identityProviderManager.authenticate(request)
                .onFailure()
                .invoke(throwable -> log.error(throwable.getMessage(), throwable));
    }

    private static Uni<SecurityIdentity> anonymous() {
        return Uni.createFrom().optional(Optional.empty());
    }

    private static boolean isExpired(Throwable throwable) {
        for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
            if (cause instanceof InvalidJwtException invalid) return invalid.hasExpired();
        }
        return false;
    }

    private String getTimezoneFromCookie(RoutingContext context) {
        Map<String, String> cookies = CookieSessionUtils.getCookieFromHeader(context);
        if (cookies != null && cookies.containsKey(TIMEZONE)) {
            return URLDecoder.decode(cookies.get(TIMEZONE), StandardCharsets.UTF_8);
        }
        return ZoneId.systemDefault().getId();
    }

    private String getTokenFromHeader(RoutingContext context) {
        if (context.request().headers().contains(HttpHeaders.AUTHORIZATION)) {
            String token = context.request().getHeader(HttpHeaders.AUTHORIZATION);
            if (StringUtils.isNotBlank(token)) {
                return token.replace("Bearer ", "");
            }
        }
        return null;
    }

    private boolean isSkipAuthorisation(RoutingContext context) {
        Optional<SecurityLifeCycleService> opsSecLifeCycleService = securityLifeCycleService.stream().findFirst();
        return opsSecLifeCycleService.isEmpty() || opsSecLifeCycleService.get().isSkipAuthorisation(context.request().path());
    }

    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext context) {
        ChallengeData challengeData = null;

        Optional<SecurityLifeCycleService> opsSecLifeCycleService = securityLifeCycleService.stream().findFirst();
        if (opsSecLifeCycleService.isPresent()) {
            challengeData = opsSecLifeCycleService.get().onUnauthorizedError(context.request().path(), context.request().headers());
        } else {
            challengeData = new ChallengeData(HttpResponseStatus.UNAUTHORIZED.code(), null, null);
        }
        return Uni.createFrom().item(challengeData);
    }

    @Override
    public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
        return Set.of(TokenAuthenticationRequest.class);
    }
}
