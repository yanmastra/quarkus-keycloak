package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.vertx.core.MultiMap;
import io.yanmastra.authentication.service.SecurityLifeCycleService;
import jakarta.enterprise.context.ApplicationScoped;

/** Like the real applications: whoever isn't logged in is sent to the login page. MCP is not skipped here. */
@ApplicationScoped
public class TestSecurityLifeCycle implements SecurityLifeCycleService {

    @Override
    public boolean isSkipAuthorisation(String path) {
        return path.startsWith("/test/");
    }

    @Override
    public ChallengeData onUnauthorizedError(String requestPath, MultiMap headers) {
        return new ChallengeData(302, "Location", "/login");
    }
}
