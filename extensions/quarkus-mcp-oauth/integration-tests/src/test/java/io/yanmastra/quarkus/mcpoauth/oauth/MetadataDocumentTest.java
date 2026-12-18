package io.yanmastra.quarkus.mcpoauth.oauth;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Which client metadata documents (CIMD) are accepted: only apps that can work as public clients with PKCE. */
class MetadataDocumentTest {

    private static final String URL = "https://chatgpt.com/oauth/client.json";

    private static JsonObject document() {
        return new JsonObject().put("client_id", URL).put("client_name", "ChatGPT")
                .put("redirect_uris", new JsonArray().add("https://chatgpt.com/connector/oauth/abc"));
    }

    @Test
    void aPublicClientIsAccepted() {
        assertDoesNotThrow(() -> McpClientRegistry.read(URL, document()));
        assertDoesNotThrow(() -> McpClientRegistry.read(URL, document().put("token_endpoint_auth_method", "none")));
    }

    /** ChatGPT's document: it can use "none", though its older single field prefers "private_key_jwt". */
    @Test
    void anAppThatListsNoneAmongItsMethodsIsAccepted() {
        assertDoesNotThrow(() -> McpClientRegistry.read(URL, document()
                .put("token_endpoint_auth_methods_supported", new JsonArray().add("none").add("private_key_jwt"))
                .put("token_endpoint_auth_method", "private_key_jwt")));
    }

    @Test
    void anAppThatCantBePublicIsRefused() {
        assertThrows(McpClientRegistry.Invalid.class, () -> McpClientRegistry.read(URL, document().put("token_endpoint_auth_method", "private_key_jwt")));
        assertThrows(McpClientRegistry.Invalid.class, () -> McpClientRegistry.read(URL, document()
                .put("token_endpoint_auth_methods_supported", new JsonArray().add("private_key_jwt"))
                .put("token_endpoint_auth_method", "none")));
    }
}
