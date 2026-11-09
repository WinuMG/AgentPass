package lk.agentpass.config;

import java.util.Arrays;
import java.util.Base64;

/**
 * The AES-256 key that encrypts secrets before they reach the database ({@code AGENTPASS_MASTER_KEY}, Base64 of
 * 32 random bytes). Kept out of git and out of logs: {@link #toString()} never shows it, and no error message
 * repeats it.
 *
 * <p>Spring binds the configured text through the constructor. The value is checked by {@link #bytes()}, not by the
 * constructor, because a failure while binding would print the rejected value in the startup error.
 */
public final class MasterKey {

    static final int KEY_BYTES = 32;

    private final String base64;

    public MasterKey(String base64) {
        this.base64 = base64;
    }

    /**
     * The 32 key bytes. The caller should wipe the returned array once the key object is built.
     *
     * @throws IllegalStateException if the value is not Base64 of exactly 32 bytes (the message never holds it)
     */
    public byte[] bytes() {
        // An unset environment variable reaches us as the literal placeholder text.
        if (base64 == null || base64.isBlank() || base64.startsWith("${")) {
            throw new IllegalStateException("agentpass.master-key is not set: set the AGENTPASS_MASTER_KEY environment"
                    + " variable to Base64 of 32 random bytes (openssl rand -base64 32)");
        }
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("agentpass.master-key (AGENTPASS_MASTER_KEY) is not valid Base64");
        }
        if (key.length != KEY_BYTES) {
            int length = key.length;
            Arrays.fill(key, (byte) 0);
            throw new IllegalStateException("agentpass.master-key (AGENTPASS_MASTER_KEY) must be Base64 of exactly "
                    + KEY_BYTES + " bytes, but it is " + length + " bytes. Generate one with: openssl rand -base64 32");
        }
        return key;
    }

    @Override
    public String toString() {
        return "MasterKey[******]";
    }
}
