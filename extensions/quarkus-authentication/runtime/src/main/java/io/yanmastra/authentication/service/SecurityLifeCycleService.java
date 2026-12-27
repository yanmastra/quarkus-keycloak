package io.yanmastra.authentication.service;

import io.yanmastra.authentication.security.UserPrincipal;
import java.util.Set;

import io.yanmastra.authentication.payload.UserTokenPayload;

public interface SecurityLifeCycleService extends io.yanmastra.quarkusBase.security.SecurityLifeCycleService {
    /**
     * The user as it is now, for a new pair of tokens at a refresh. The id of the payload must be {@code userId},
     * the {@code getId()} of the payload the user logged in with.
     *
     * @return the payload, or {@code null} to refuse the refresh (user removed or inactive). An exception fails the
     * refresh too, but keeps the login cookies, so it is for failures that may pass.
     */
    default UserTokenPayload onCreateAccessTokenPayload(String userId){
        return null;
    }

    /**
     * Called once per request, when the authorities of the principal are first needed; add to {@code authorities}
     * what the token only refers to. This may run on the event loop, so use memory only: no database, no blocking
     * calls.
     */
    default void onResolveAuthorities(UserPrincipal principal, Set<String> authorities) {
    }
}
