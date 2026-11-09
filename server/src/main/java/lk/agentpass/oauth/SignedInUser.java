package lk.agentpass.oauth;

import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.authn.SessionKeys;

/**
 * Who is logged in to this browser session, as set by {@code authn.LoginController}.
 */
record SignedInUser(UUID userId, Instant authTime) {

    static Optional<SignedInUser> from(HttpSession session) {
        if (session == null
                || !(session.getAttribute(SessionKeys.USER_ID) instanceof UUID userId)
                || !(session.getAttribute(SessionKeys.AUTH_TIME) instanceof Instant authTime)) {
            return Optional.empty();
        }
        return Optional.of(new SignedInUser(userId, authTime));
    }
}
