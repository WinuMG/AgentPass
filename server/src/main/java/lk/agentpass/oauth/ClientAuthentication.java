package lk.agentpass.oauth;

/**
 * Outcome of {@link ClientAuthenticator}.
 */
public sealed interface ClientAuthentication {

    /** The app proved who it is (a public client only names itself). */
    record Authenticated(Client client) implements ClientAuthentication {
    }

    /**
     * Refused.
     *
     * @param error           {@code invalid_client} or {@code invalid_request}
     * @param usedBasic       the app tried HTTP Basic, so a 401 must carry {@code WWW-Authenticate: Basic}
     * @param tooManyAttempts too many failures from the caller's address ({@link ClientAuthLimiter}): answered 429
     */
    record Failed(String error, String description, boolean usedBasic, boolean tooManyAttempts)
            implements ClientAuthentication {

        Failed(String error, String description, boolean usedBasic) {
            this(error, description, usedBasic, false);
        }
    }
}
