package lk.agentpass.ciba;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * One approval request ("ticket"), as kept in Redis. It never holds the {@code auth_req_id} itself: Redis keys the
 * ticket by its SHA-256, and the user's pages know it only by {@link #requestId}.
 *
 * @param requestId      random id for the user's approval pages
 * @param consentId      the consent in force when the agent asked; the token is bound to it ({@code cid})
 * @param bindingMessage the exact text the user approves (already checked by {@link BindingMessages})
 * @param details        the one action approved (RFC 9396), or {@code null} when the agent named none
 */
public record CibaRequest(String requestId, String clientId, UUID agentId, UUID userId, UUID consentId,
        List<String> scopes, String resource, String bindingMessage, Status status, Instant createdAt,
        Instant expiresAt, ApprovalDetails details) {

    public CibaRequest {
        scopes = List.copyOf(scopes);
    }

    /** A request that does not name its action. */
    public CibaRequest(String requestId, String clientId, UUID agentId, UUID userId, UUID consentId,
            List<String> scopes, String resource, String bindingMessage, Status status, Instant createdAt,
            Instant expiresAt) {
        this(requestId, clientId, agentId, userId, consentId, scopes, resource, bindingMessage, status, createdAt,
                expiresAt, null);
    }

    /** Where the user's decision stands. */
    public enum Status {
        PENDING, APPROVED, DENIED;

        String value() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Status of(String value) {
            return valueOf(value.toUpperCase(Locale.ROOT));
        }
    }
}
