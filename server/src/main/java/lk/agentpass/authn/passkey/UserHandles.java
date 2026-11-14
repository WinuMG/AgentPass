package lk.agentpass.authn.passkey;

import com.yubico.webauthn.data.ByteArray;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.UUID;

/**
 * The WebAuthn user handle of an account: its UUID as 16 bytes. The handle is stored on the user's devices, so it
 * must carry no personal data (never the email).
 */
public final class UserHandles {

    static final int LENGTH = 16;

    private UserHandles() {
    }

    public static ByteArray of(UUID userId) {
        return new ByteArray(ByteBuffer.allocate(LENGTH)
                .putLong(userId.getMostSignificantBits())
                .putLong(userId.getLeastSignificantBits())
                .array());
    }

    /** The user id, or empty when the bytes are not a 16-byte handle we made. */
    public static Optional<UUID> userId(ByteArray handle) {
        if (handle == null || handle.size() != LENGTH) {
            return Optional.empty();
        }
        ByteBuffer bytes = ByteBuffer.wrap(handle.getBytes());
        return Optional.of(new UUID(bytes.getLong(), bytes.getLong()));
    }
}
