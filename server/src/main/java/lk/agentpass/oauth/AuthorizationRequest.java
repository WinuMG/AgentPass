package lk.agentpass.oauth;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;
import java.util.Set;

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
 * @param prompt        OIDC {@code prompt} values ({@code none}, {@code login}, {@code consent},
 *                      {@code select_account}); empty when the app sent none
 * @param maxAge        OIDC {@code max_age}: the oldest login, in seconds, the app accepts; {@code null} for any
 */
public record AuthorizationRequest(
        String clientId,
        String redirectUri,
        List<String> scopes,
        String state,
        String codeChallenge,
        String nonce,
        String resource,
        Set<String> prompt,
        Long maxAge) implements Serializable {

    @Serial
    private static final long serialVersionUID = 2L;

    public static final String PROMPT_NONE = "none";
    public static final String PROMPT_LOGIN = "login";
    public static final String PROMPT_CONSENT = "consent";
    public static final String PROMPT_SELECT_ACCOUNT = "select_account";

    public AuthorizationRequest {
        scopes = List.copyOf(scopes);
        prompt = prompt == null ? Set.of() : Set.copyOf(prompt);
    }

    /** A request without {@code prompt} or {@code max_age}. */
    public AuthorizationRequest(String clientId, String redirectUri, List<String> scopes, String state,
            String codeChallenge, String nonce, String resource) {
        this(clientId, redirectUri, scopes, state, codeChallenge, nonce, resource, Set.of(), null);
    }

    /** The app asked not to show any page: answer at once, with an error if the user would have to act. */
    public boolean promptNone() {
        return prompt.contains(PROMPT_NONE);
    }
}
