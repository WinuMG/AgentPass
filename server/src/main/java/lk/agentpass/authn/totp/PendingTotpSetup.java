package lk.agentpass.authn.totp;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;

/**
 * A two-step setup that the user has not confirmed yet, kept only in the server session.
 *
 * @param secret   the new secret (base32); never log it
 * @param started  when setup began; it expires after {@link TotpSetupController#SETUP_TTL}
 * @param attempts wrong codes so far
 */
record PendingTotpSetup(String secret, Instant started, int attempts) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    PendingTotpSetup withFailedAttempt() {
        return new PendingTotpSetup(secret, started, attempts + 1);
    }

    @Override
    public String toString() {
        return "PendingTotpSetup[started=" + started + ", attempts=" + attempts + "]";
    }
}
