package lk.agentpass.oauth;

/**
 * Outcome of {@link AccessTokenVerifier}.
 */
public sealed interface AccessTokenVerification {

    /** Signature, type and claims all check out. */
    record Verified(VerifiedAccessToken token) implements AccessTokenVerification {
    }

    /**
     * Refused. The reason is for server logs and tests only; clients get a generic {@code invalid_token}.
     */
    record Rejected(String reason) implements AccessTokenVerification {
    }
}
