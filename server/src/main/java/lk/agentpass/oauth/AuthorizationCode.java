package lk.agentpass.oauth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What a one-time authorization code stands for, saved in Redis until the app swaps the code for tokens.
 *
 * @param clientId      the app the code was issued to
 * @param userId        the user who allowed it
 * @param scopes        the allowed scopes
 * @param redirectUri   must be sent again, unchanged, to the token endpoint
 * @param codeChallenge PKCE S256 challenge the token endpoint checks the verifier against; {@code null} only when
 *                      the app has "Require PKCE" off and sent none (then {@code nonce} is set)
 * @param nonce         OIDC nonce for the ID token, or {@code null}
 * @param authTime      when the user logged in; becomes {@code auth_time} in the ID token
 * @param notAfter      the latest moment its access token may expire: the end of an agent consent; {@code null}
 *                      for apps (the normal lifetime)
 * @param consentId     the agent consent behind the code, carried in the token as {@code cid} so revoking the
 *                      consent stops the token at once; {@code null} for apps
 * @param resource      the API the access token is for (RFC 8707), or {@code null}: its {@code aud}, and the token
 *                      endpoint refuses any other
 */
public record AuthorizationCode(
        String clientId,
        UUID userId,
        List<String> scopes,
        String redirectUri,
        String codeChallenge,
        String nonce,
        Instant authTime,
        Instant notAfter,
        UUID consentId,
        String resource) {

    public AuthorizationCode {
        scopes = List.copyOf(scopes);
    }

    static AuthorizationCode of(AuthorizationRequest request, UUID userId, Instant authTime) {
        return new AuthorizationCode(request.clientId(), userId, request.scopes(), request.redirectUri(),
                request.codeChallenge(), request.nonce(), authTime, null, null, request.resource());
    }

    /** A code for an agent, bound to the user's consent: it ends when the consent ends, and dies with it. */
    static AuthorizationCode forConsent(AuthorizationRequest request, UUID userId, Instant authTime,
            UUID consentId, Instant consentEnd) {
        return new AuthorizationCode(request.clientId(), userId, request.scopes(), request.redirectUri(),
                request.codeChallenge(), request.nonce(), authTime, consentEnd, consentId, request.resource());
    }
}
