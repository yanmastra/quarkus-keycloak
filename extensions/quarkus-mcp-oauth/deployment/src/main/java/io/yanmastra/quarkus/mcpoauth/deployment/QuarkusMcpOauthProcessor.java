package io.yanmastra.quarkus.mcpoauth.deployment;

import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.AdditionalJpaModelBuildItem;
import io.quarkus.hibernate.orm.runtime.PersistenceUnitUtil;
import io.yanmastra.quarkus.mcpoauth.McpConnections;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthClient;
import io.yanmastra.quarkus.mcpoauth.oauth.DefaultMcpConsentPage;
import io.yanmastra.quarkus.mcpoauth.oauth.McpCleanup;
import io.yanmastra.quarkus.mcpoauth.oauth.McpClientRegistry;
import io.yanmastra.quarkus.mcpoauth.oauth.McpMetadataFetcher;
import io.yanmastra.quarkus.mcpoauth.oauth.McpOAuthRoutes;
import io.yanmastra.quarkus.mcpoauth.oauth.McpOAuthStore;
import io.yanmastra.quarkus.mcpoauth.oauth.McpRateLimiter;
import io.yanmastra.quarkus.mcpoauth.oauth.McpRequestSigner;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthCode;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthConnection;
import io.yanmastra.quarkus.mcpoauth.domain.McpOAuthToken;
import io.yanmastra.quarkus.mcpoauth.security.McpAuthenticationMechanism;
import io.yanmastra.quarkus.mcpoauth.security.McpEndpointPolicy;
import io.yanmastra.quarkus.mcpoauth.security.McpIdentityProvider;
import io.yanmastra.quarkus.mcpoauth.security.McpPaths;
import io.yanmastra.quarkus.mcpoauth.security.McpRequestLog;
import io.yanmastra.quarkus.mcpoauth.security.McpTokens;

import java.util.List;
import java.util.Set;

class QuarkusMcpOauthProcessor {

    private static final String FEATURE = "quarkus-mcp-oauth";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    @BuildStep
    AdditionalBeanBuildItem registerBeans() {
        return AdditionalBeanBuildItem.builder()
                .addBeanClasses(McpAuthenticationMechanism.class, McpEndpointPolicy.class, McpIdentityProvider.class,
                        McpPaths.class, McpTokens.class, McpOAuthRoutes.class, McpOAuthStore.class, McpClientRegistry.class,
                        McpMetadataFetcher.class, McpRequestSigner.class, McpRateLimiter.class, McpCleanup.class,
                        DefaultMcpConsentPage.class, McpConnections.class, McpRequestLog.class)
                .setUnremovable()
                .build();
    }

    /**
     * Puts the tables in the default persistence unit, also when the application limits that one to its own packages
     * or has other units beside it.
     */
    @BuildStep
    void registerEntities(BuildProducer<AdditionalJpaModelBuildItem> entities) {
        for (Class<?> entity : List.of(McpOAuthClient.class, McpOAuthConnection.class, McpOAuthCode.class, McpOAuthToken.class)) {
            entities.produce(new AdditionalJpaModelBuildItem(entity.getName(), Set.of(PersistenceUnitUtil.DEFAULT_PERSISTENCE_UNIT_NAME)));
        }
    }
}
