package lk.agentpass.oauth;

import java.util.List;

/**
 * The grant types {@code /token} supports ({@link #SUPPORTED}, also what discovery publishes), and the ones only AI
 * agents are registered with ({@link #AGENT_ONLY}).
 */
public final class GrantTypes {

    public static final String AUTHORIZATION_CODE = "authorization_code";
    public static final String REFRESH_TOKEN = "refresh_token";
    public static final String CLIENT_CREDENTIALS = "client_credentials";

    /** RFC 8693: an agent swaps a user's token for one that acts for that user. */
    public static final String TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange";
    /** OpenID CIBA: the user approves one risky action on their own device. */
    public static final String CIBA = "urn:openid:params:grant-type:ciba";

    public static final List<String> SUPPORTED = List.of(AUTHORIZATION_CODE, REFRESH_TOKEN, CLIENT_CREDENTIALS);

    /**
     * Stored on agents' clients only. Not in {@link #SUPPORTED} until {@code /token} implements them: until then
     * discovery does not publish them, {@code /token} answers {@code unsupported_grant_type}, and the Apps page
     * (ClientRules) never accepts them.
     */
    public static final List<String> AGENT_ONLY = List.of(TOKEN_EXCHANGE, CIBA);

    private GrantTypes() {
    }
}
