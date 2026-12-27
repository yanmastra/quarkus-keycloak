package io.yanmastra.authentication.security;

import io.quarkus.arc.Arc;
import io.quarkus.arc.ArcContainer;
import io.quarkus.arc.InstanceHandle;
import io.yanmastra.authentication.service.SecurityLifeCycleService;
import jakarta.json.JsonNumber;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonIncludeProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.quarkus.runtime.annotations.RegisterForReflection;
import io.quarkus.security.credential.Credential;
import io.quarkus.security.credential.TokenCredential;
import io.smallrye.jwt.auth.principal.DefaultJWTCallerPrincipal;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import org.eclipse.microprofile.jwt.Claims;
import org.jboss.logging.Logger;
import org.jose4j.jwt.JwtClaims;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@RegisterForReflection
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIncludeProperties(value = {"id", "username", "name", "email", "profile_name", "current_tenant", "tenant_access", "authorities"})
public class UserPrincipal extends DefaultJWTCallerPrincipal implements io.yanmastra.quarkusBase.security.UserPrincipal, Credential {
    private static final Logger log = Logger.getLogger(UserPrincipal.class);
    public static final String tenantAccess = "tenant_access";
    public static final String currentTenant = "current_tenant";
    public static final String sessionState = "session_state";
    public static final String permissions = "permissions";
    private Set<String> authorities = null;
    private final JwtClaims claims;
    private final TokenCredential credential;
    private Map<String, Object> additionalClaims = null;
    private String timezone;

    public UserPrincipal(JwtClaims claims, TokenCredential credential) {
        super(credential == null ? null : credential.getType(), claims);
        this.claims = claims;
        this.credential = credential;
    }

    @JsonProperty("id")
    public String getUserId() {
        return claims.getClaimValueAsString(Claims.sub.name());
    }

    @JsonProperty("username")
    public String getUsername() {
        return claims.getClaimValueAsString(Claims.preferred_username.name());
    }

    public String getName() {
        return claims.getClaimValueAsString(Claims.preferred_username.name());
    }

    @JsonProperty("email")
    public String getEmail() {
        return claims.getClaimValueAsString(Claims.email.name());
    }

    @JsonProperty("profile_name")
    public String getProfileName() {
        return claims.getClaimValueAsString(Claims.full_name.name());
    }

    @JsonProperty(currentTenant)
    public String getCurrentTenant() {
        return claims.getClaimValueAsString(currentTenant);
    }

    @JsonProperty("authorities")
    public Set<String> getAuthorities() {
        if (authorities != null) return authorities;

        Set<String> authorities = new HashSet<>(super.getGroups());
        Map<String, Object> claimMaps = claims.getClaimsMap();

        if (claimMaps.containsKey(permissions) && claimMaps.get(permissions) instanceof JsonArray arrPermissions) {
            try {
                authorities.addAll(arrPermissions.stream().map(v -> {
                    if (v instanceof JsonString jsonString) return jsonString.getString().toLowerCase();
                    return null;
                }).filter(Objects::nonNull).collect(Collectors.toSet()));
            } catch (Exception e) {
                log.warn(e.getMessage(), new RuntimeException(e));
            }
        }

        if (claimMaps.containsKey("realm_access") && claimMaps.get("realm_access") instanceof JsonObject realmAccess && realmAccess.containsKey("roles")) {
            try {
                authorities.addAll(realmAccess.getJsonArray("roles").stream().map(v -> {
                    if (v instanceof JsonString sValue) return sValue.getString().toLowerCase();
                    return null;
                }).filter(Objects::nonNull).collect(Collectors.toSet()));
            } catch (Exception e) {
                log.warn(e.getMessage(), new RuntimeException(e));
            }
        }

        if (claimMaps.containsKey("resource_access") && claimMaps.get("resource_access") instanceof JsonObject resAccess) {
            try {
                if (!resAccess.isEmpty()) {
                    for (String key: resAccess.keySet()) {
                        if (resAccess.get(key) instanceof JsonObject roleAccChild && roleAccChild.containsKey("roles")) {
                            authorities.add(key);
                            authorities.addAll(roleAccChild.getJsonArray("roles").stream().map(v -> {
                                if (v instanceof JsonString sValue) return sValue.getString().toLowerCase();
                                return null;
                            }).filter(Objects::nonNull).collect(Collectors.toSet()));
                        }
                    }
                }
            } catch (Exception e) {
                log.warn(e.getMessage(), new RuntimeException(e));
            }
        }
        // assigned before the hook, so that a hook asking for the authorities again does not recurse
        this.authorities = authorities;
        resolveAuthorities(authorities);
        return authorities;
    }

    private void resolveAuthorities(Set<String> resolved) {
        ArcContainer container = Arc.container();
        if (container == null) return;
        try (InstanceHandle<SecurityLifeCycleService> handle = container.instance(SecurityLifeCycleService.class)) {
            if (handle.isAvailable()) handle.get().onResolveAuthorities(this, resolved);
        } catch (Exception e) {
            log.error("onResolveAuthorities failed: " + e.getMessage(), e);
        }
    }

    @JsonProperty(tenantAccess)
    public Set<String> tenantAccess() {
        if (claims.hasClaim(tenantAccess) && claims.getClaimValue(tenantAccess) instanceof JsonArray tenantAccessValue) {
            return tenantAccessValue.stream().map(tenantCode -> {
                if (tenantCode instanceof JsonString tenantCodeString) return tenantCodeString.getString().toLowerCase();
                return null;
            }).filter(Objects::nonNull).collect(Collectors.toSet());
        }
        return Set.of();
    }

    /** Id of the login session ({@code sid}); for tokens of other issuers, their {@code session_state}. */
    @JsonIgnore
    public String getSessionState() {
        String sessionId = stringClaim(Constant.CLAIM_SESSION_ID);
        return sessionId != null ? sessionId : stringClaim(sessionState);
    }

    /** When the user logged in, in epoch seconds, or {@code null} when the token does not say. */
    @JsonIgnore
    public Long getAuthTime() {
        Object value = claims.getClaimValue(Constant.CLAIM_AUTH_TIME);
        if (value instanceof Number number) return number.longValue();
        if (value instanceof JsonNumber number) return number.longValue();
        return null;
    }

    private String stringClaim(String name) {
        Object value = claims.getClaimValue(name);
        if (value == null) return null;
        return value instanceof JsonString string ? string.getString() : value.toString();
    }

    @Override
    public boolean equals(Object obj) {
        if (obj == null) return false;
        if (!(obj instanceof UserPrincipal upObj)) return false;
        return Objects.equals(getUserId(), upObj.getUserId()) && Objects.equals(getSessionState(), upObj.getSessionState());
    }

    @JsonIgnore
    public TokenCredential getCredential() {
        return credential;
    }

    public Object getAdditionalClaim(String key) {
        if (additionalClaims == null) fetchAdditionalClaims();
        return additionalClaims.get(key);
    }

    private void fetchAdditionalClaims() {
        Map<String, Object> additionalClaimsMap = new HashMap<>();
        Set<String> keys = Stream.of(Claims.values()).map(Enum::name)
                .filter(name -> !Claims.UNKNOWN.name().equals(name))
                .collect(Collectors.toSet());

        for (String name: claims.getClaimsMap().keySet()) {
            if (!keys.contains(name)) {
                additionalClaimsMap.put(name, claims.getClaimValue(name));
            }
        }
        additionalClaims = Collections.unmodifiableMap(additionalClaimsMap);
    }

    @Override
    public String getTimezone() {
        return timezone;
    }

    @Override
    public void setTimezone(String timezone) {
        this.timezone = timezone;
    }

    @Override
    public String toString() {
        return "UserPrincipal{" +
                "authorities=" + authorities +
                ", claims=" + claims +
                ", credential=" + credential +
                ", additionalClaims=" + additionalClaims +
                '}';
    }
}
