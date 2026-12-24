package lk.agentpass.oauth;

import lk.agentpass.web.Secrets;

/**
 * Client secrets are long random values, so a fast SHA-256 hash is enough (no Argon2id needed, unlike passwords).
 */
public final class ClientSecrets {

    private ClientSecrets() {
    }

    /** Lower-case hex SHA-256 of the secret, as stored in {@code clients.secret_hash}. */
    public static String hash(String secret) {
        return Secrets.sha256Hex(secret);
    }
}
