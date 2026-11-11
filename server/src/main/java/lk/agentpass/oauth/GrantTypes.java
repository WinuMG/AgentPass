package lk.agentpass.oauth;

import java.util.List;

/**
 * The grant types {@code /token} supports; also what discovery publishes.
 */
public final class GrantTypes {

    public static final String AUTHORIZATION_CODE = "authorization_code";
    public static final String REFRESH_TOKEN = "refresh_token";
    public static final String CLIENT_CREDENTIALS = "client_credentials";

    public static final List<String> SUPPORTED = List.of(AUTHORIZATION_CODE, REFRESH_TOKEN, CLIENT_CREDENTIALS);

    private GrantTypes() {
    }
}
