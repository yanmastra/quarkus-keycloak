package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every MCP request is logged like a web request, with the user, tenant and app; never with the token. */
@QuarkusTest
class RequestLogTest {

    private final List<String> lines = new CopyOnWriteArrayList<>();
    private final Logger logger = Logger.getLogger("io.yanmastra.quarkusBase.logging.LoggingRequestFilter");
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord record) {
            lines.add(record.getMessage());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void listen() {
        logger.addHandler(handler);
    }

    @AfterEach
    void stop() {
        logger.removeHandler(handler);
    }

    @Test
    void mcpRequestsAreLogged() throws InterruptedException {
        String token = Mcp.connect("shop-a", "ann");
        Mcp.callOnce(token, "whoami");
        Mcp.request().body(Mcp.INITIALIZE).post("/mcp");
        Thread.sleep(200);
        assertTrue(lines.stream().anyMatch(l -> l.contains("--> POST /mcp, by:ann@shop-a via Test app <-- 200 in ")), String.join("\n", lines));
        assertTrue(lines.stream().anyMatch(l -> l.contains("--> POST /mcp, by:Unauthenticated <-- 401")), String.join("\n", lines));
        assertTrue(lines.stream().noneMatch(l -> l.contains(token)));
    }
}
