package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The logged-in user's account, for the React account page. Later days add passkeys, TOTP and connected agents.
 *
 * <p>{@code GET /api/account}: 200 with the account, or 401 {@code not_logged_in}.
 */
@RestController
public class AccountController {

    private final UserRepository users;

    public AccountController(UserRepository users) {
        this.users = users;
    }

    @GetMapping("/api/account")
    ResponseEntity<?> account(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(SessionKeys.USER_ID) instanceof UUID userId)) {
            return notLoggedIn();
        }
        Optional<User> user = users.findById(userId);
        if (user.isEmpty()) {
            // The account was deleted while this session was open.
            session.invalidate();
            return notLoggedIn();
        }
        return ResponseEntity.ok(new AccountView(
                user.get().getEmail(),
                (Instant) session.getAttribute(SessionKeys.AUTH_TIME),
                (String) session.getAttribute(SessionKeys.LOGIN_METHOD)));
    }

    private static ResponseEntity<?> notLoggedIn() {
        return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
    }

    /**
     * What the account page shows.
     *
     * @param email       the account's email
     * @param authTime    when this session logged in
     * @param loginMethod how this session logged in
     */
    record AccountView(String email, Instant authTime, String loginMethod) {
    }
}
