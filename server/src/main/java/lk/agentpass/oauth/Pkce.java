package lk.agentpass.oauth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * Proof Key for Code Exchange (RFC 7636), {@code S256} method only.
 */
public final class Pkce {

    private Pkce() {
    }

    /**
     * Checks that {@code BASE64URL(SHA-256(verifier))} equals the challenge sent to {@code /authorize}.
     */
    public static boolean verify(String verifier, String challenge) {
        if (verifier == null || challenge == null) {
            return false;
        }
        byte[] hash = sha256(verifier.getBytes(StandardCharsets.US_ASCII));
        String computed = Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        // constant-time comparison: does not leak timing information
        return MessageDigest.isEqual(
                computed.getBytes(StandardCharsets.US_ASCII),
                challenge.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
