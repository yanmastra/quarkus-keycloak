package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkiverse.mcp.server.Tool;
import io.quarkus.security.identity.SecurityIdentity;
import io.yanmastra.authentication.security.UserPrincipal;
import io.yanmastra.quarkus.mcpoauth.McpConnection;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;

import java.util.TreeSet;

public class TestTools {

    @Inject
    SecurityIdentity identity;

    /** Reads the identity the way the applications' services do. */
    @Tool(description = "Who am I")
    String whoami() {
        UserPrincipal principal = (UserPrincipal) identity.getPrincipal();
        McpConnection connection = McpConnection.of(identity).orElseThrow();
        return principal.getUserId() + "@" + principal.getCurrentTenant() + " " + new TreeSet<>(principal.getAuthorities())
                + " write=" + connection.write() + " app=" + connection.clientName() + " principal=" + principal;
    }

    @RolesAllowed("admin")
    @Tool(description = "Staff only")
    String staff() {
        return "staff secret";
    }

    @RolesAllowed("tenant")
    @Tool(description = "Tenants only")
    String tenant() {
        return "tenant ok";
    }
}
