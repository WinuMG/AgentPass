package lk.agentpass.authn;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.totp.TotpService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Checks an email + password login (FR-01), with rate limiting.
 *
 * <p>An unknown email takes as long as a wrong password: the password is checked against a dummy Argon2id hash
 * anyway, so response times do not reveal which emails have an account.
 */
@Service
public class LoginService {

    /** Same limit as sign-up; longer inputs are refused before any hashing work. */
    static final int MAX_PASSWORD_LENGTH = 128;

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final LoginRateLimiter rateLimiter;
    private final TotpService totp;
    private final AuditService audit;
    private final String dummyHash;

    public LoginService(UserRepository users, PasswordEncoder passwordEncoder, LoginRateLimiter rateLimiter,
            TotpService totp, AuditService audit) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.rateLimiter = rateLimiter;
        this.totp = totp;
        this.audit = audit;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /**
     * Checks the login and records a failure when it is wrong.
     *
     * @param email    as typed by the user; normalised here
     * @param password as typed by the user; never logged
     * @param clientIp the caller's IP address, for the per-IP limit
     */
    public LoginResult login(String email, String password, String clientIp) {
        String normalizedEmail = EmailAddress.normalize(email);
        if (rateLimiter.isBlocked(normalizedEmail, clientIp)) {
            audit.record(AuditEvent.of(AuditEventType.LOGIN_RATE_LIMITED)
                    .withResult(AuditResult.BLOCKED)
                    .withUser(accountId(normalizedEmail))
                    .withIp(clientIp)
                    .withDetails(Map.of("method", "password")));
            return new LoginResult.Blocked();
        }
        if (password == null || password.isEmpty() || password.length() > MAX_PASSWORD_LENGTH) {
            rateLimiter.recordFailure(normalizedEmail, clientIp);
            UUID known = accountId(normalizedEmail);
            failure(known, clientIp, known == null ? "unknown_account" : "bad_password");
            return new LoginResult.InvalidCredentials();
        }

        Optional<User> user = normalizedEmail.isEmpty()
                ? Optional.empty()
                : users.findByEmailIgnoreCase(normalizedEmail);
        String storedHash = user.map(User::getPasswordHash).orElse(null);
        // Always run exactly one Argon2id check, even without a real hash, so timing is the same.
        boolean passwordMatches = passwordEncoder.matches(password, storedHash != null ? storedHash : dummyHash);

        // A disabled account gets the same answer as a wrong password and is counted the same way, so the answer
        // does not tell an attacker the password was right.
        if (storedHash == null || !passwordMatches || user.get().isDisabled()) {
            rateLimiter.recordFailure(normalizedEmail, clientIp);
            // The audit log (admins only) may say why; the answer to the caller never does.
            String reason = user.isEmpty() ? "unknown_account"
                    : storedHash == null || !passwordMatches ? "bad_password" : "disabled";
            failure(user.map(User::getId).orElse(null), clientIp, reason);
            return new LoginResult.InvalidCredentials();
        }
        if (totp.isEnabled(user.get().getId())) {
            // Not logged in yet; the email's counter is cleared only after the second step.
            return new LoginResult.SecondStepRequired(user.get().getId(), normalizedEmail);
        }
        rateLimiter.clearEmail(normalizedEmail);
        audit.record(AuditEvent.of(AuditEventType.LOGIN_SUCCESS)
                .withUser(user.get().getId())
                .withIp(clientIp)
                .withDetails(Map.of("method", "password")));
        return new LoginResult.Success(user.get().getId());
    }

    /** The account with this email, if any. Never the email itself: a mistyped address is not logged. */
    private UUID accountId(String normalizedEmail) {
        return normalizedEmail.isEmpty() ? null
                : users.findByEmailIgnoreCase(normalizedEmail).map(User::getId).orElse(null);
    }

    private void failure(UUID userId, String clientIp, String reason) {
        audit.record(AuditEvent.of(AuditEventType.LOGIN_FAILURE)
                .withResult(AuditResult.FAILURE)
                .withUser(userId)
                .withIp(clientIp)
                .withDetails(Map.of("method", "password", "reason", reason)));
    }
}
