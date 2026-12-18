package io.yanmastra.quarkus.mcpoauth.security;

import io.quarkiverse.mcp.server.http.runtime.config.McpHttpServersBuildTimeConfig;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.List;

/**
 * Which requests go to an MCP server. Covers every server the application defines, and everything below its path.
 */
@ApplicationScoped
public class McpPaths {

    private final List<String> roots;

    @Inject
    McpPaths(McpHttpServersBuildTimeConfig servers, @ConfigProperty(name = "quarkus.http.root-path", defaultValue = "/") String httpRoot) {
        roots = servers.servers().values().stream()
                .map(server -> trim(trim(httpRoot) + trim(server.http().rootPath())))
                .toList();
    }

    boolean isMcp(RoutingContext request) {
        // The normalized path is what the router uses to find the endpoint.
        String path = request.normalizedPath();
        return roots.stream().anyMatch(root -> path.equals(root) || path.startsWith(root + "/"));
    }

    /** The JSON endpoints of the OAuth flow, which never use the web login. */
    boolean isOAuthApi(RoutingContext request) {
        String path = request.normalizedPath();
        return path.startsWith("/.well-known/oauth-") || path.equals("/oauth/token") || path.equals("/oauth/register")
                || path.equals("/oauth/revoke");
    }

    /** With a leading slash and without a trailing one; "" for the root, which then covers every path. */
    private static String trim(String path) {
        String bare = path.replaceAll("^/+|/+$", "");
        return bare.isEmpty() ? "" : "/" + bare;
    }
}
