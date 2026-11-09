package lk.agentpass.oauth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Client secrets are long random values, so a fast SHA-256 hash is enough (no Argon2id needed, unlike passwords).
 */
public final class ClientSecrets {

    private ClientSecrets() {
    }

    /** Lower-case hex SHA-256 of the secret, as stored in {@code clients.secret_hash}. */
    public static String hash(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
