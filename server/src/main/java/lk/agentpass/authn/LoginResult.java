package lk.agentpass.authn;

import java.util.UUID;

/**
 * The outcome of a password login attempt.
 */
public sealed interface LoginResult {

    /** Email and password are correct and no second step is needed. */
    record Success(UUID userId) implements LoginResult {
    }

    /**
     * Email and password are correct, but the account has two-step login on: not logged in until a TOTP code is
     * given. The email's failure counter is kept until then.
     */
    record SecondStepRequired(UUID userId, String normalizedEmail) implements LoginResult {
    }

    /**
     * Wrong password, unknown email, a disabled account, or an account without a password: deliberately not told
     * apart.
     */
    record InvalidCredentials() implements LoginResult {
    }

    /** Too many recent failures for this email or IP address; the password was not checked. */
    record Blocked() implements LoginResult {
    }
}
