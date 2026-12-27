package io.yanmastra.authentication.security;

import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.identity.AuthenticationRequestContext;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.SecurityIdentityAugmentor;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import org.jboss.logging.Logger;

/**
 * Refuses logged out and blocked sessions. It is an augmentor, so it covers every mechanism that accepts a token, not
 * only the one of this extension. When the blocked sessions cannot be read, the token is refused as well.
 */
@ApplicationScoped
public class SuspendedSessionAugmentor implements SecurityIdentityAugmentor {
    private static final Logger log = Logger.getLogger(SuspendedSessionAugmentor.class);

    @Override
    public Uni<SecurityIdentity> augment(SecurityIdentity identity, AuthenticationRequestContext context) {
        if (!(identity.getPrincipal() instanceof UserPrincipal principal)) {
            return Uni.createFrom().item(identity);
        }
        return SuspendedSessions.isBlockedAsync(principal.getUserId(), principal.getSessionState(), principal.getAuthTime())
                .onFailure().invoke(e -> log.error("Could not read the blocked sessions from the cache, refusing the request: " + e.getMessage(), e))
                .onFailure().transform(AuthenticationFailedException::new)
                .map(blocked -> {
                    if (blocked) throw new AuthenticationFailedException("The session has been logged out");
                    return identity;
                });
    }
}
