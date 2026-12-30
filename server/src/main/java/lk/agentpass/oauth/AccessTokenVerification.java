package lk.agentpass.oauth;

/**
 * Outcome of {@link AccessTokenVerifier}.
 */
public sealed interface AccessTokenVerification {

    /** Signature, type and claims all check out. */
    record Verified(VerifiedAccessToken token) implements AccessTokenVerification {
    }

    /**
     * Refused. The reason is for the audit log, server logs and tests only; clients get a generic
     * {@code invalid_token}.
     *
     * @param token what is in the token when it is genuine but no longer good (its reason is then one short fixed
     *              word), so the refusal can be recorded for the right agent and person; {@code null} for everything
     *              AgentPass did not make itself. Never use it to allow anything
     */
    record Rejected(String reason, VerifiedAccessToken token) implements AccessTokenVerification {

        Rejected(String reason) {
            this(reason, null);
        }
    }
}
