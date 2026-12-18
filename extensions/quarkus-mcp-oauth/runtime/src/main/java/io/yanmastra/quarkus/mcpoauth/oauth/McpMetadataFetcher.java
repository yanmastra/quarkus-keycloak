package io.yanmastra.quarkus.mcpoauth.oauth;

import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonObject;
import io.vertx.core.net.SocketAddress;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.TimeUnit;

/**
 * Fetches a Client ID Metadata Document. Its address comes from a stranger, so only public https servers are asked,
 * on the address that was checked (no second DNS lookup), without redirects, for at most 3 seconds and 64 KB.
 */
@ApplicationScoped
public class McpMetadataFetcher {

    static final int MAX_BYTES = 64 * 1024;
    static final int TIMEOUT_MS = 3000;

    @Inject
    Vertx vertx;

    public JsonObject fetch(String url) throws McpClientRegistry.Invalid {
        URI uri;
        try {
            uri = new URI(url);
        } catch (Exception e) {
            throw invalid("is not a valid address");
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null) throw invalid("must use https");
        if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) throw invalid("may not contain a user name or fragment");
        if (uri.getRawPath() == null || uri.getRawPath().length() < 2) throw invalid("must have a path");

        String host = uri.getHost();
        InetAddress address = publicAddress(host);
        int port = uri.getPort() == -1 ? 443 : uri.getPort();
        String path = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());

        HttpClient client = vertx.createHttpClient(new HttpClientOptions()
                .setSsl(true).setVerifyHost(true).setForceSni(true).setTrustAll(false)
                .setConnectTimeout(TIMEOUT_MS).setIdleTimeout(TIMEOUT_MS).setIdleTimeoutUnit(TimeUnit.MILLISECONDS)
                .setKeepAlive(false).setMaxRedirects(0));
        Promise<Buffer> body = Promise.promise();
        try {
            RequestOptions request = new RequestOptions()
                    .setMethod(HttpMethod.GET)
                    .setServer(SocketAddress.inetSocketAddress(port, address.getHostAddress()))
                    .setHost(host).setPort(port).setURI(path).setSsl(true)
                    .setFollowRedirects(false)
                    .putHeader("Accept", "application/json")
                    .putHeader("User-Agent", "quarkus-mcp-oauth");
            client.request(request).onFailure(body::tryFail).onSuccess(req -> req.send().onFailure(body::tryFail).onSuccess(response -> {
                if (response.statusCode() != 200) {
                    body.tryFail("answered " + response.statusCode());
                    response.request().reset();
                    return;
                }
                Buffer collected = Buffer.buffer();
                response.handler(chunk -> {
                    if (collected.length() + chunk.length() > MAX_BYTES) {
                        body.tryFail("is larger than " + MAX_BYTES / 1024 + " KB");
                        response.request().reset();
                    } else {
                        collected.appendBuffer(chunk);
                    }
                });
                response.exceptionHandler(body::tryFail);
                response.endHandler(v -> body.tryComplete(collected));
            }));

            Buffer document = body.future().toCompletionStage().toCompletableFuture().get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return new JsonObject(document);
        } catch (java.util.concurrent.TimeoutException e) {
            throw invalid("did not answer within " + TIMEOUT_MS / 1000 + " seconds");
        } catch (java.util.concurrent.ExecutionException e) {
            throw invalid("could not be read: " + e.getCause().getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw invalid("could not be read");
        } catch (RuntimeException e) {
            throw invalid("is not a JSON document");
        } finally {
            client.close();
        }
    }

    /** The address to connect to; refused when the host has any address that isn't on the public internet. */
    static InetAddress publicAddress(String host) throws McpClientRegistry.Invalid {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw invalid("has an unknown host");
        }
        for (InetAddress address : addresses) {
            if (!isPublic(address)) throw invalid("is not on the public internet");
        }
        return addresses[0];
    }

    public static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address) {
            int first = b[0] & 0xff, second = b[1] & 0xff;
            if (first == 0 || first >= 240) return false;                       // "this network", reserved, broadcast
            if (first == 100 && second >= 64 && second < 128) return false;     // carrier-grade NAT
            if (first == 192 && second == 0 && (b[2] & 0xff) == 0) return false; // IETF protocol assignments
            if (first == 198 && (second == 18 || second == 19)) return false;   // benchmarking
            return true;
        }
        if ((b[0] & 0xfe) == 0xfc) return false;                                // unique local fc00::/7
        if ((b[0] & 0xff) == 0xfe && (b[1] & 0xc0) == 0xc0) return false;       // site local fec0::/10
        if (b[0] == 0x00 && b[1] == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b) return false; // NAT64
        if (b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && (b[3] & 0xff) == 0xb8) return false;           // documentation
        boolean mappedOrCompatible = true;                                      // ::ffff:a.b.c.d and ::a.b.c.d
        for (int i = 0; i < 10; i++) mappedOrCompatible &= b[i] == 0;
        return !mappedOrCompatible;
    }

    private static McpClientRegistry.Invalid invalid(String problem) {
        return new McpClientRegistry.Invalid("invalid_client", "The client metadata document " + problem);
    }
}
