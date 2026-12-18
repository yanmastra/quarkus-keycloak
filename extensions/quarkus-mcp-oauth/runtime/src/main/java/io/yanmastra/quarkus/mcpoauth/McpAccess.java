package io.yanmastra.quarkus.mcpoauth;

import java.util.Objects;
import java.util.Set;

/**
 * Answer of {@link McpAccessProvider#resolve}.
 */
public sealed interface McpAccess {

    /**
     * The connection may be used. The agent acts as this user, inside the tenant of the connection.
     *
     * @param username    login name
     * @param email       required: the authentication library treats a user without an email as not logged in
     * @param fullName    shown name, may be null
     * @param authorities everything the agent may do; compared in lower case
     */
    record Allowed(String username, String email, String fullName, Set<String> authorities) implements McpAccess {
        public Allowed {
            if (email == null || email.isBlank()) throw new IllegalArgumentException("A user needs an email for agent access");
            authorities = Set.copyOf(authorities);
        }
    }

    /**
     * The connection exists, but may not be used now.
     *
     * @param reason shown to the AI app's user, for example "Agent access is turned off"
     */
    record Denied(String reason) implements McpAccess {
        public Denied {
            Objects.requireNonNull(reason);
        }
    }

    static McpAccess allowed(String username, String email, String fullName, Set<String> authorities) {
        return new Allowed(username, email, fullName, authorities);
    }

    static McpAccess denied(String reason) {
        return new Denied(reason);
    }
}
