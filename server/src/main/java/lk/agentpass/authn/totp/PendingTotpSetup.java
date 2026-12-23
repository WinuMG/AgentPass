package lk.agentpass.authn.totp;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;

/**
 * A two-step setup that the user has not confirmed yet, kept only in the server session. Sessions are stored in
 * Redis, so the new secret is kept there encrypted ({@link TotpService#sealPending}), like every stored secret.
 *
 * @param sealedSecret the new secret (base32), encrypted for this user, Base64; never log it
 * @param started  when setup began; it expires after {@link TotpSetupController#SETUP_TTL}
 * @param attempts wrong codes so far
 */
record PendingTotpSetup(String sealedSecret, Instant started, int attempts) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    PendingTotpSetup withFailedAttempt() {
        return new PendingTotpSetup(sealedSecret, started, attempts + 1);
    }

    @Override
    public String toString() {
        return "PendingTotpSetup[started=" + started + ", attempts=" + attempts + "]";
    }
}
