package lk.agentpass.authn.passkey;

import java.time.Instant;
import java.util.UUID;

/**
 * What the account page shows about a passkey. Never the credential id or the public key.
 *
 * @param backedUp the passkey is synced to other devices (for example through a password manager)
 */
public record PasskeyView(UUID id, String name, Instant createdAt, Instant lastUsedAt, boolean backedUp) {

    static PasskeyView of(Passkey passkey) {
        return new PasskeyView(passkey.getId(), passkey.getName(), passkey.getCreatedAt(), passkey.getLastUsedAt(),
                passkey.isBackupState());
    }
}
