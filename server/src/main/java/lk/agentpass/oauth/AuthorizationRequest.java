package lk.agentpass.oauth;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * A {@code /authorize} request that passed every check of {@link AuthorizeRequestValidator}.
 *
 * @param clientId      the registered app
 * @param redirectUri   exactly one of the app's registered redirect URIs
 * @param scopes        requested scopes, all allowed for the app, without duplicates
 * @param state         returned unchanged to the app; {@code null} if the app sent none
 * @param codeChallenge PKCE S256 challenge, checked by the token endpoint; {@code null} only for a confidential app
 *                      with "Require PKCE" off that sent none (then {@code nonce} is set)
 * @param nonce         OIDC nonce for the ID token; {@code null} if the app sent none
 * @param resource      the API the access token is for (RFC 8707), as listed in {@code agentpass.resources};
 *                      {@code null} when the app asked for none (the token is then for the app itself)
 */
public record AuthorizationRequest(
        String clientId,
        String redirectUri,
        List<String> scopes,
        String state,
        String codeChallenge,
        String nonce,
        String resource) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public AuthorizationRequest {
        scopes = List.copyOf(scopes);
    }
}
