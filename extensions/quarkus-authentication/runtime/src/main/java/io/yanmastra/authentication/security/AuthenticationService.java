package io.yanmastra.authentication.security;

import jakarta.ws.rs.NotAuthorizedException;
import io.quarkus.arc.ManagedContext;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.smallrye.jwt.build.Jwt;
import io.smallrye.jwt.build.JwtClaimsBuilder;
import io.smallrye.jwt.util.KeyUtils;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.vertx.ext.web.RoutingContext;
import io.yanmastra.authentication.payload.UserTokenPayload;
import io.yanmastra.authentication.service.SecurityLifeCycleService;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.jwt.Claims;
import org.jboss.logging.Logger;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;

import javax.crypto.SecretKey;
import java.net.URI;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static io.yanmastra.authentication.security.Constant.*;
import static io.yanmastra.authentication.security.UserPrincipal.*;

@Singleton
public class AuthenticationService {

    @ConfigProperty(name = PROP_SMALLRYE_JWT_ISSUER, defaultValue = "-")
    String issuer;
    @ConfigProperty(name = PROP_ACCESS_TOKEN_LIFETIME, defaultValue = "5m")
    Duration accessTokenLifetime;
    @ConfigProperty(name = PROP_REFRESH_TOKEN_LIFETIME, defaultValue = "3h")
    Duration refreshTokenLifetime;
    @ConfigProperty(name = PROP_REFRESH_TOKEN_MAX_LIFETIME, defaultValue = "7d")
    Duration refreshTokenMaxLifetime;
    @ConfigProperty(name = PROP_SECURITY_TOKEN_ENCRYPTION_SECRET, defaultValue = "-")
    String tokenEncryptionSecret;
    @ConfigProperty(name = PROP_MP_PUBLIC_KEY_LOCATION, defaultValue = "-")
    String publicKeyLocation;
    @ConfigProperty(name = PROP_ALLOWED_JWT_ISSUER, defaultValue = "*")
    String allowedJwtIssuer;
    @ConfigProperty(name = PROP_SECURITY_IS_ENCRYPT_ACCESS_TOKEN, defaultValue = "false")
    String securityIsEncryptAccessToken;

    @Inject
    Logger log;

    @Inject
    RoutingContext routingContext;

    public static final String keyAccessToken = "access_token";
    public static final String keyRefreshToken = "refresh_token";
    public static final String keyData = "data";
    public static final String keyExpiredAt = "expired_at";
    public static final String keyRefreshExpiredAt = "refresh_expired_at";

    private JwtConsumer jwtConsumer = null;
    private JwtConsumer getJwtConsumer() {
        if (jwtConsumer == null) {
            if (StringUtils.isBlank(publicKeyLocation) || "-".equals(publicKeyLocation)) throw new RuntimeException("Missing required property " + PROP_MP_PUBLIC_KEY_LOCATION);
            try {
                if (StringUtils.isBlank(tokenEncryptionSecret) || "-".equals(tokenEncryptionSecret)) {
                    throw new RuntimeException("Missing required property " + PROP_SECURITY_TOKEN_ENCRYPTION_SECRET);
                }

                SecretKey secretKey = KeyUtils.createSecretKeyFromSecret(tokenEncryptionSecret);
                PublicKey publicKey = Constant.getPublicKey(publicKeyLocation);

                JwtConsumerBuilder jcb = new JwtConsumerBuilder()
                        .setRequireExpirationTime()
                        .setEnableRequireEncryption()
                        .setVerificationKey(publicKey)
                        .setDecryptionKey(secretKey);

                jcb = getJwtConsumerBuilder(jcb, allowedJwtIssuer);
                jwtConsumer = jcb.build();
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }
        return jwtConsumer;
    }


    // --- login ---

    /**
     * Starts a new login session: a short lived access token and a refresh token for it. Nothing is stored on the
     * server.
     */
    public Map<String, Object> createAccessToken(UserTokenPayload userTokenPayload) {
        return createAccessToken(userTokenPayload, null, null);
    }

    /**
     * Like {@link #createAccessToken(UserTokenPayload)}, with a chosen issuer and session id; either may be
     * {@code null}. A session id must be new for every login, otherwise an earlier logout of it still applies.
     */
    public Map<String, Object> createAccessToken(UserTokenPayload userTokenPayload, String issuer, String sessionId) {
        return issueTokens(userTokenPayload,
                StringUtils.isBlank(issuer) ? getIssuer() : issuer,
                StringUtils.isBlank(sessionId) ? UUID.randomUUID().toString() : sessionId,
                Instant.now().getEpochSecond());
    }

    /** Signing does not block, so the tokens are made right away. Call it from the request thread. */
    public Uni<Map<String, Object>> createAccessTokenAsync(UserTokenPayload userTokenPayload) {
        try {
            return Uni.createFrom().item(createAccessToken(userTokenPayload));
        } catch (RuntimeException e) {
            return Uni.createFrom().failure(e);
        }
    }

    // --- refresh ---

    /**
     * The standard refresh with rotation: a new access token and a new refresh token for the same login session, with
     * the payload {@code SecurityLifeCycleService.onCreateAccessTokenPayload} gives now. The old refresh token stays
     * usable until it expires, so requests refreshing at the same moment all succeed.
     * <p>
     * Blocking: the hook usually reads a database.
     *
     * @throws NotAuthorizedException when the token is not a valid refresh token, the login is older than the maximum
     *                                lifetime, the session was logged out or blocked, or the hook returns
     *                                {@code null} for the user
     */
    public Map<String, Object> createAccessToken(String refreshToken) {
        return createAccessToken(refreshToken, (UserTokenPayload) null);
    }

    /** Like {@link #createAccessToken(String)}, but with a payload the caller already has. */
    public Map<String, Object> createAccessToken(String refreshToken, UserTokenPayload payload) {
        if (StringUtils.isBlank(refreshToken)) throw new BadRequestException("Missing refresh token!");

        String userId;
        String sessionId;
        String tokenIssuer;
        long authTime;
        try {
            JwtClaims claims = getRefreshTokenClaims(refreshToken);
            userId = claims.getSubject();
            sessionId = claims.getStringClaimValue(CLAIM_SESSION_ID);
            tokenIssuer = claims.getIssuer();
            Number loggedInAt = claims.getClaimValue(CLAIM_AUTH_TIME, Number.class);
            if (!TOKEN_USE_REFRESH.equals(claims.getStringClaimValue(CLAIM_TOKEN_USE))
                    || StringUtils.isAnyBlank(userId, sessionId) || loggedInAt == null) {
                throw unauthorized("Invalid refresh token");
            }
            authTime = loggedInAt.longValue();
        } catch (BadRequestException | MalformedClaimException e) {
            throw unauthorized("Invalid refresh token");
        }

        if (!Instant.now().isBefore(Instant.ofEpochSecond(authTime).plus(refreshTokenMaxLifetime))) {
            throw unauthorized("The login has reached its maximum lifetime");
        }
        boolean blocked;
        try {
            blocked = SuspendedSessions.isBlocked(userId, sessionId, authTime);
        } catch (RuntimeException e) {
            // refused like a request, but the login itself may still be good
            log.error("Could not read the blocked sessions from the cache, refusing the refresh: " + e.getMessage(), e);
            throw new BlockedSessionsUnavailableException();
        }
        if (blocked) {
            throw unauthorized("The session has been logged out");
        }

        if (payload == null) payload = payloadOf(userId);
        if (payload == null) throw unauthorized("The user may not log in any more");
        if (!userId.equals(payload.getId())) {
            throw new IllegalStateException("The payload of a refresh must belong to the user of the refresh token");
        }
        return issueTokens(payload, StringUtils.isBlank(tokenIssuer) ? getIssuer() : tokenIssuer, sessionId, authTime);
    }

    public Uni<Map<String, Object>> createAccessTokenAsync(String refreshToken) {
        return createAccessTokenAsync(refreshToken, null);
    }

    /** Non-blocking variant of {@link #createAccessToken(String, UserTokenPayload)}; runs on a worker thread. */
    public Uni<Map<String, Object>> createAccessTokenAsync(String refreshToken, UserTokenPayload payload) {
        return Uni.createFrom().item(() -> createAccessToken(refreshToken, payload))
                .runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
    }

    private UserTokenPayload payloadOf(String userId) {
        ManagedContext requestContext = Arc.container().requestContext();
        boolean activate = !requestContext.isActive();
        if (activate) requestContext.activate();
        try (InstanceHandle<SecurityLifeCycleService> handle = Arc.container().instance(SecurityLifeCycleService.class)) {
            if (!handle.isAvailable()) throw new IllegalStateException("Please implement SecurityLifeCycleService");
            return handle.get().onCreateAccessTokenPayload(userId);
        } finally {
            if (activate) requestContext.terminate();
        }
    }

    // --- logout and blocking ---

    /** Stops the access and refresh tokens of one login session. */
    public void logout(String userId, String sessionId) {
        SuspendedSessions.block(userId, sessionId, keepBlockedFor());
    }

    public Uni<Void> logoutAsync(String userId, String sessionId) {
        return SuspendedSessions.blockAsync(userId, sessionId, keepBlockedFor());
    }

    /** Stops every login session the user has now; a login made afterwards works. */
    public void logoutAll(String userId) {
        SuspendedSessions.block(userId, SuspendedSessions.ALL, keepBlockedFor());
    }

    public Uni<Void> logoutAllAsync(String userId) {
        return SuspendedSessions.blockAsync(userId, SuspendedSessions.ALL, keepBlockedFor());
    }

    /** The longest a token issued before now can still be used. */
    private Duration keepBlockedFor() {
        return refreshTokenLifetime.compareTo(accessTokenLifetime) >= 0 ? refreshTokenLifetime : accessTokenLifetime;
    }

    // --- tokens ---

    private Map<String, Object> issueTokens(UserTokenPayload userTokenPayload, String issuer, String sessionId, long authTime) {
        if (StringUtils.isBlank(tokenEncryptionSecret) || "-".equals(tokenEncryptionSecret)) throw new BadRequestException("Please set property \"" + PROP_SECURITY_TOKEN_ENCRYPTION_SECRET + "\".");

        Instant now = Instant.now();
        Instant loginEndsAt = Instant.ofEpochSecond(authTime).plus(refreshTokenMaxLifetime);
        Instant accessExpiredAt = earliest(now.plus(accessTokenLifetime), loginEndsAt);
        Instant refreshExpiredAt = earliest(now.plus(refreshTokenLifetime), loginEndsAt);

        JwtClaimsBuilder accessClaims = createClaimsForAccess(userTokenPayload, accessExpiredAt, issuer)
                .claim(CLAIM_SESSION_ID, sessionId)
                .claim(CLAIM_AUTH_TIME, authTime);
        String accessToken = Boolean.parseBoolean(securityIsEncryptAccessToken) ?
                accessClaims.jws().keyId(sessionId).innerSign().encryptWithSecret(tokenEncryptionSecret) :
                accessClaims.jws().keyId(sessionId).sign();

        String refreshToken = Jwt.claims().subject(userTokenPayload.getId())
                .issuer(issuer)
                .claim(CLAIM_SESSION_ID, sessionId)
                .claim(CLAIM_AUTH_TIME, authTime)
                .claim(CLAIM_TOKEN_USE, TOKEN_USE_REFRESH)
                .expiresAt(refreshExpiredAt)
                .jws()
                .innerSign().encryptWithSecret(tokenEncryptionSecret);

        return new HashMap<>(Map.of(
                keyAccessToken, accessToken,
                keyRefreshToken, refreshToken,
                keyData, userTokenPayload,
                keyExpiredAt, accessExpiredAt.atZone(ZoneId.of("UTC")),
                keyRefreshExpiredAt, refreshExpiredAt.atZone(ZoneId.of("UTC"))
        ));
    }

    /** A refresh refused only because the blocked sessions cannot be read; the login cookies are kept. */
    static final class BlockedSessionsUnavailableException extends NotAuthorizedException {
        BlockedSessionsUnavailableException() {
            super("The session cannot be checked at the moment", unauthorizedResponse());
        }
    }

    private static Instant earliest(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private static NotAuthorizedException unauthorized(String message) {
        return new NotAuthorizedException(message, unauthorizedResponse());
    }

    /** With a body: the error mapper of quarkus-base fails on a client error without one. */
    private static Response unauthorizedResponse() {
        return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of()).build();
    }

    private JwtClaimsBuilder createClaimsForAccess(UserTokenPayload userTokenPayload, Instant expiredAt, String issuer) {
        JwtClaimsBuilder jwtClaimsBuilder = Jwt.claims()
                .preferredUserName(userTokenPayload.getUsername())
                .claim(Claims.email, userTokenPayload.getEmail())
                .claim(Claims.full_name, userTokenPayload.getFullName())
                .subject(userTokenPayload.getId())
                .issuer(issuer)
                .claim(permissions, userTokenPayload.getPermission())
                .expiresAt(expiredAt);

        if (userTokenPayload.getTenantAccess() != null && !userTokenPayload.getTenantAccess().isEmpty()) {
            jwtClaimsBuilder.claim(tenantAccess, userTokenPayload.getTenantAccess());
            if (StringUtils.isNotBlank(userTokenPayload.getCurrentTenant())) {
                jwtClaimsBuilder.claim(currentTenant, userTokenPayload.getCurrentTenant());
            }
        }

        if (userTokenPayload.getAttributes() != null && !userTokenPayload.getAttributes().isEmpty()) {
            for (String key : userTokenPayload.getAttributes().keySet()) {
                jwtClaimsBuilder.claim(key, userTokenPayload.getAttributes().get(key));
            }
        }

        return jwtClaimsBuilder;
    }

    public Response createAccessTokenResponse(UserTokenPayload userTokenPayload) {
        return Response.ok(createAccessToken(userTokenPayload)).build();
    }

    public Response createAccessTokenResponse(String refreshToken) {
        return Response.ok(createAccessToken(refreshToken)).build();
    }

    private String getIssuer() {
        if (StringUtils.isBlank(issuer) || "-".equals(issuer)) {
            URI uri = URI.create(routingContext.request().absoluteURI());
            return uri.getScheme() + "://" + uri.getAuthority();
        }
        return issuer;
    }

    public JwtClaims getRefreshTokenClaims(String refreshToken) {
        if (StringUtils.isBlank(tokenEncryptionSecret)) throw new BadRequestException("Please set property \"" + PROP_SECURITY_TOKEN_ENCRYPTION_SECRET + "\".");
        if (StringUtils.isBlank(refreshToken)) throw new BadRequestException("Invalid refresh token");

        try {
            return getJwtConsumer().processToClaims(refreshToken);
        } catch (Exception e) {
            throw new BadRequestException(e.getMessage(), e);
        }
    }

    public static JwtConsumerBuilder getJwtConsumerBuilder(JwtConsumerBuilder jcb, String allowedJwtIssuer) {
        if (StringUtils.isNotBlank(allowedJwtIssuer) && !"*".equals(allowedJwtIssuer)) {
            String[] issuers = allowedJwtIssuer.split(",");
            if (issuers.length > 1) {
                jcb = jcb.setExpectedIssuers(true, issuers);
            } else {
                jcb = jcb.setExpectedIssuer(true, allowedJwtIssuer);
            }
        }
        return jcb;
    }
}
