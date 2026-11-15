package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Optional;
import lk.agentpass.authn.totp.TotpService;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The logged-in user's account, for the React account page.
 *
 * <p>{@code GET /api/account}: 200 with the account, or 401 {@code not_logged_in} (also for a deleted or disabled
 * account, whose session is ended, and for a login still waiting for its TOTP code).
 */
@RestController
public class AccountController {

    private final AccountStatus accounts;
    private final TotpService totp;

    public AccountController(AccountStatus accounts, TotpService totp) {
        this.accounts = accounts;
        this.totp = totp;
    }

    @GetMapping("/api/account")
    ResponseEntity<?> account(HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
        }
        HttpSession session = request.getSession(false);
        return ResponseEntity.ok(new AccountView(
                user.get().getEmail(),
                (Instant) session.getAttribute(SessionKeys.AUTH_TIME),
                (String) session.getAttribute(SessionKeys.LOGIN_METHOD),
                totp.isEnabled(user.get().getId())));
    }

    /**
     * What the account page shows.
     *
     * @param email       the account's email
     * @param authTime    when this session logged in
     * @param loginMethod how this session logged in
     * @param totpEnabled two-step login is on
     */
    record AccountView(String email, Instant authTime, String loginMethod, boolean totpEnabled) {
    }
}
