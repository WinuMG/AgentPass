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
     * @param error     {@code invalid_client} or {@code invalid_request}
     * @param usedBasic the app tried HTTP Basic, so a 401 must carry {@code WWW-Authenticate: Basic}
     */
    record Failed(String error, String description, boolean usedBasic) implements ClientAuthentication {
    }
}
