package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Who is logged in to the current browser session, for the page API controllers.
 *
 * @param userId   the logged-in user
 * @param authTime when this session logged in
 */
public record SessionUser(UUID userId, Instant authTime) {

    public static Optional<SessionUser> of(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null
                || !(session.getAttribute(SessionKeys.USER_ID) instanceof UUID userId)
                || !(session.getAttribute(SessionKeys.AUTH_TIME) instanceof Instant authTime)) {
            return Optional.empty();
        }
        return Optional.of(new SessionUser(userId, authTime));
    }
}
