package lk.agentpass.authn;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * A login whose password was right but whose second step (a TOTP code) is still missing. While this is in the
 * session, the session is NOT logged in: {@link SessionKeys#USER_ID} is not set.
 *
 * @param userId   who is logging in
 * @param email    for clearing the email's failure counter after the full login
 * @param started  the second step must follow within a few minutes
 * @param attempts wrong codes in this session so far
 */
public record MfaPending(UUID userId, String email, Instant started, int attempts) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public MfaPending withFailedAttempt() {
        return new MfaPending(userId, email, started, attempts + 1);
    }

    @Override
    public String toString() {
        return "MfaPending[user=" + userId + ", attempts=" + attempts + "]";
    }
}
