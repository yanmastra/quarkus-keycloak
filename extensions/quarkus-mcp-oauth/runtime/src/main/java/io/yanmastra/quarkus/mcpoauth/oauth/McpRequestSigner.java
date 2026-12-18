package io.yanmastra.quarkus.mcpoauth.oauth;

import io.vertx.core.json.JsonObject;
import io.yanmastra.quarkus.mcpoauth.McpOAuthConfig;
import io.yanmastra.quarkus.mcpoauth.security.McpTokens;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * Signs the authorization request into the consent form, bound to the logged-in user. The decision then can't be
 * sent for another user or with changed parameters, which also protects it against cross-site requests.
 */
@ApplicationScoped
public class McpRequestSigner {

    static final Duration LIFETIME = Duration.ofMinutes(10);

    private final byte[] key;

    @Inject
    McpRequestSigner(McpOAuthConfig config) {
        String configured = config.signingKey().orElse(null);
        if (configured != null && configured.length() < 32) {
            throw new IllegalArgumentException("mcp.oauth.signing-key must have at least 32 characters");
        }
        key = (configured != null ? configured : McpTokens.random()).getBytes(StandardCharsets.UTF_8);
    }

    String sign(JsonObject request) {
        JsonObject signed = request.copy().put("exp", Instant.now().plus(LIFETIME).getEpochSecond());
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(signed.encode().getBytes(StandardCharsets.UTF_8));
        return payload + "." + mac(payload);
    }

    /** The signed request; empty when the signature is wrong or the form is older than 10 minutes. */
    Optional<JsonObject> verify(String token) {
        if (token == null || token.length() > 16_384) return Optional.empty();
        int dot = token.indexOf('.');
        if (dot < 0) return Optional.empty();
        String payload = token.substring(0, dot);
        if (!MessageDigest.isEqual(mac(payload).getBytes(StandardCharsets.US_ASCII), token.substring(dot + 1).getBytes(StandardCharsets.US_ASCII))) {
            return Optional.empty();
        }
        try {
            JsonObject request = new JsonObject(new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8));
            Long exp = request.getLong("exp");
            return exp != null && Instant.now().getEpochSecond() < exp ? Optional.of(request) : Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private String mac(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
