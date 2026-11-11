package lk.agentpass.oauth;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The checked content of an access token. Holds no token text, so it is safe to log.
 *
 * @param subject   the user id, or the client id for a machine token ({@code sub})
 * @param clientId  the app the token was issued to
 * @param scopes    the granted scopes
 * @param jti       the token's unique id
 * @param issuedAt  when the token was made
 * @param expiresAt when the token stops being valid
 * @param audience  who the token is for ({@code aud})
 */
public record VerifiedAccessToken(String subject, String clientId, Set<String> scopes, String jti, Instant issuedAt,
        Instant expiresAt, List<String> audience) {

    public VerifiedAccessToken {
        // Keeps the token's order: introspection answers echo the scope string as it was issued.
        scopes = Collections.unmodifiableSet(new LinkedHashSet<>(scopes));
        audience = List.copyOf(audience);
    }

    public boolean hasScope(String scope) {
        return scopes.contains(scope);
    }
}
