package com.open.spring.security;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Ends the MVC (form login) sessions a uid holds. tokenVersion ends its JWTs, but a session is
 * a separate way in, tracked in MvcSecurityConfig's SessionRegistry.
 *
 * Expiry isn't instant server-side destruction: ConcurrentSessionFilter enforces it the next
 * time that session is used, which is enough, since the old session is unusable from then on.
 */
@Component
@RequiredArgsConstructor
public class ActiveSessions {

    private final SessionRegistry sessionRegistry;

    /** Expires every session uid holds. */
    public void expire(String uid) {
        expire(uid, null);
    }

    /** Expires every session uid holds except keepSessionId (the caller's own; null keeps none). */
    public void expire(String uid, String keepSessionId) {
        for (Object principal : sessionRegistry.getAllPrincipals()) {
            String principalUid = (principal instanceof UserDetails userDetails)
                ? userDetails.getUsername()
                : String.valueOf(principal);
            if (!uid.equals(principalUid)) {
                continue;
            }
            for (SessionInformation session : sessionRegistry.getAllSessions(principal, false)) {
                if (!session.getSessionId().equals(keepSessionId)) {
                    session.expireNow();
                }
            }
        }
    }
}
