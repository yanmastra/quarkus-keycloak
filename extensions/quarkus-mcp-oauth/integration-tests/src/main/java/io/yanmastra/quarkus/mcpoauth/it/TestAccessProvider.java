package io.yanmastra.quarkus.mcpoauth.it;

import io.yanmastra.quarkus.mcpoauth.McpAccess;
import io.yanmastra.quarkus.mcpoauth.McpAccessProvider;
import io.yanmastra.quarkus.mcpoauth.McpConnection;
import jakarta.inject.Singleton;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

import io.quarkus.security.identity.SecurityIdentity;
import io.yanmastra.authentication.security.UserPrincipal;
import io.yanmastra.quarkus.mcpoauth.McpTenant;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Singleton
public class TestAccessProvider implements McpAccessProvider {

    final Set<String> switchedOff = ConcurrentHashMap.newKeySet();
    volatile boolean broken;

    @Inject
    EntityManager em;

    /** Who sells where: "multi" works in two shops, "nobody" in none. */
    static List<String> tenantsOf(String user) {
        return switch (user) {
            case "multi" -> List.of("shop-a", "shop-b");
            case "nobody" -> List.of();
            case "bob" -> List.of("shop-b");
            default -> List.of("shop-a");
        };
    }

    @Override
    public Optional<String> webUserId(SecurityIdentity identity) {
        return identity.getPrincipal() instanceof UserPrincipal principal ? Optional.ofNullable(principal.getUserId()) : Optional.empty();
    }

    @Override
    public String loginPath(String returnPath) {
        return "/login?redirect=" + URLEncoder.encode(returnPath, StandardCharsets.UTF_8);
    }

    @Override
    public List<McpTenant> connectableTenants(String userId) {
        return tenantsOf(userId).stream().map(t -> new McpTenant(t, "Shop " + t, !switchedOff.contains(t))).toList();
    }

    @Override
    public String accessSettingsPath(String tenantId) {
        return "/settings/agent-access";
    }

    @Override
    public McpAccess resolve(McpConnection connection) {
        if (broken) throw new IllegalStateException("secret detail of the database");
        // The real applications look the user up in the database here.
        em.createNativeQuery("select 1").getSingleResult();
        if (switchedOff.contains(connection.tenantId())) return McpAccess.denied("Agent access is turned off");
        if (!tenantsOf(connection.userId()).contains(connection.tenantId())) return McpAccess.denied("This user is no longer in this shop");
        return McpAccess.allowed(connection.userId(), connection.userId() + "@example.com", "User " + connection.userId(), Set.of("TENANT"));
    }
}
