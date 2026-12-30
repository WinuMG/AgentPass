package lk.agentpass.oauth;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
 * @param actor     for a delegated token (Token Exchange): the agent acting for {@code subject} ({@code act.sub});
 *                  otherwise {@code null}
 * @param consentId the agent consent the token stands on ({@code cid}), or {@code null}
 * @param singleUse a token for one approved action (CIBA, {@code "single_use": true}): {@code /introspect} calls it
 *                  active once only
 * @param authorizationDetails what exactly a single-use token was approved for (RFC 9396, e.g. one payment), or
 *                  {@code null}
 * @param agentGeneration the agent's number when the token was made ({@code gen}, ADR 0008), or {@code null}
 */
public record VerifiedAccessToken(String subject, String clientId, Set<String> scopes, String jti, Instant issuedAt,
        Instant expiresAt, List<String> audience, String actor, UUID consentId, boolean singleUse,
        List<Map<String, Object>> authorizationDetails, Long agentGeneration) {

    public VerifiedAccessToken {
        // Keeps the token's order: introspection answers echo the scope string as it was issued.
        scopes = Collections.unmodifiableSet(new LinkedHashSet<>(scopes));
        audience = List.copyOf(audience);
    }

    public boolean hasScope(String scope) {
        return scopes.contains(scope);
    }

    /** A token an agent got by Token Exchange to act for someone. */
    public boolean isDelegated() {
        return actor != null;
    }

    /** A client's token for itself (client credentials): the subject is the client. */
    public boolean isMachine() {
        return subject.equals(clientId);
    }
}
