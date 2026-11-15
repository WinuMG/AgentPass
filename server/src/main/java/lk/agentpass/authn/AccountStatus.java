package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The one answer to "may this account still be used?": it exists and an admin has not disabled it. Every login path,
 * every session-based endpoint and every token check asks here, so disabling an account works everywhere at once.
 */
@Component
public class AccountStatus {

    private final UserRepository users;

    public AccountStatus(UserRepository users) {
        this.users = users;
    }

    public boolean isActive(UUID userId) {
        return userId != null && users.existsByIdAndDisabledFalse(userId);
    }

    public Optional<User> activeUser(UUID userId) {
        return userId == null ? Optional.empty() : users.findById(userId).filter(user -> !user.isDisabled());
    }

    /**
     * The logged-in user of this request, if the account may still be used. A session whose account was deleted or
     * disabled is ended here.
     */
    public Optional<User> signedIn(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(SessionKeys.USER_ID) instanceof UUID userId)) {
            return Optional.empty();
        }
        Optional<User> user = activeUser(userId);
        if (user.isEmpty()) {
            session.invalidate();
        }
        return user;
    }
}
