package lk.agentpass.authn;

import java.util.UUID;

/**
 * The outcome of a password login attempt.
 */
public sealed interface LoginResult {

    /** Email and password are correct. */
    record Success(UUID userId) implements LoginResult {
    }

    /** Wrong password, unknown email, or an account without a password: deliberately not told apart. */
    record InvalidCredentials() implements LoginResult {
    }

    /** Too many recent failures for this email or IP address; the password was not checked. */
    record Blocked() implements LoginResult {
    }
}
