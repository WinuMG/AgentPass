package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import lk.agentpass.authn.totp.TotpService;
import lk.agentpass.config.ConsoleSettings;
import lk.agentpass.roles.Role;
import lk.agentpass.roles.UserRoles;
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
    private final ConsoleSettings console;
    private final AccountActivity activity;
    private final UserRoles userRoles;

    public AccountController(AccountStatus accounts, TotpService totp, ConsoleSettings console,
            AccountActivity activity, UserRoles userRoles) {
        this.accounts = accounts;
        this.totp = totp;
        this.console = console;
        this.activity = activity;
        this.userRoles = userRoles;
    }

    @GetMapping("/api/account")
    ResponseEntity<?> account(HttpServletRequest request) {
        Optional<User> user = accounts.signedIn(request);
        if (user.isEmpty()) {
            return ApiProblems.problem(HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
        }
        HttpSession session = request.getSession(false);
        Set<Role> roles = userRoles.of(user.get().getId());
        return ResponseEntity.ok(new AccountView(
                user.get().getEmail(),
                (Instant) session.getAttribute(SessionKeys.AUTH_TIME),
                (String) session.getAttribute(SessionKeys.LOGIN_METHOD),
                totp.isEnabled(user.get().getId()),
                roles.contains(Role.ADMIN),
                roles.isEmpty() ? null : console.url(),
                activity.connectedAgents(user.get().getId()),
                activity.approvalsWaiting(user.get().getId())));
    }

    /**
     * What the account page shows.
     *
     * @param email       the account's email
     * @param authTime    when this session logged in
     * @param loginMethod how this session logged in
     * @param totpEnabled two-step login is on
     * @param admin       the account is an administrator
     * @param consoleUrl  where the console is, for an account with any console role (the console still asks for a
     *                    strong login); {@code null} for everyone else
     * @param connectedAgents  AI agents allowed to act for the user right now
     * @param approvalsWaiting approval requests waiting for the user's answer
     */
    record AccountView(String email, Instant authTime, String loginMethod, boolean totpEnabled, boolean admin,
            String consoleUrl, int connectedAgents, int approvalsWaiting) {
    }
}
