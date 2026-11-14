package lk.agentpass.oauth;

import java.time.Instant;
import java.util.Set;

/**
 * The checked content of an access token. Holds no token text, so it is safe to log.
 *
 * @param subject   the user id ({@code sub})
 * @param clientId  the app the token was issued to
 * @param scopes    the granted scopes
 * @param jti       the token's unique id
 * @param expiresAt when the token stops being valid
 */
public record VerifiedAccessToken(String subject, String clientId, Set<String> scopes, String jti,
        Instant expiresAt) {

    public VerifiedAccessToken {
        scopes = Set.copyOf(scopes);
    }

    public boolean hasScope(String scope) {
        return scopes.contains(scope);
    }
}
