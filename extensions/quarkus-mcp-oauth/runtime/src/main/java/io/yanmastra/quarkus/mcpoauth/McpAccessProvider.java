package io.yanmastra.quarkus.mcpoauth;

import io.quarkus.security.identity.SecurityIdentity;

import java.util.List;
import java.util.Optional;

/**
 * What the application tells the extension about its users and tenants. The application must have exactly one bean
 * implementing this; without it the build fails.
 */
public interface McpAccessProvider {

    /**
     * The user behind the current web login, for the consent page; empty when nobody is logged in. Never an AI app:
     * the consent page is not part of the MCP endpoint, so agents' tokens don't reach it.
     */
    Optional<String> webUserId(SecurityIdentity identity);

    /**
     * Where to send a visitor who must log in first, and come back to {@code returnPath} afterwards.
     *
     * @param returnPath always a local path starting with a single slash, query included
     */
    String loginPath(String returnPath);

    /**
     * Tenants this user may connect an AI app to. Empty when the user may not connect any. Platform staff get only
     * the tenants they work in themselves.
     */
    List<McpTenant> connectableTenants(String userId);

    /**
     * Local page where the user can switch agent access on for a tenant, linked from the consent page when it is
     * off. Null when there is no such page.
     */
    default String accessSettingsPath(String tenantId) {
        return null;
    }

    /**
     * Decides whether a connection may be used right now, and with which rights. Called on every request and never
     * cached, so switching agent access off or removing a role works on the next call. It may use the database: it
     * runs on a worker thread, without a transaction. Nobody is logged in yet at this point, so use only the given
     * connection and not the current identity.
     * <p>
     * Check that the user is active, still belongs to the connection's tenant, and that the tenant has agent access
     * switched on. Never grant platform-staff rights, even if the user has them.
     */
    McpAccess resolve(McpConnection connection);
}
