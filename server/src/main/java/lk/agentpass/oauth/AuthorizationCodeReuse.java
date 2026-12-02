package lk.agentpass.oauth;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.oauth.AuthorizationCodeStore.UsedCode;
import lk.agentpass.oauth.TokenService.AccessToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * What happens when a login code comes back after it was used (RFC 6749, Section 4.1.2: the server SHOULD revoke the
 * tokens previously issued from it). Two parties hold the code and AgentPass cannot tell which one is the real app,
 * so everything the code produced is stopped, like a reused refresh token: the refresh token family
 * ({@link RefreshFamilies}) and the access token (deny-list). The answer to the caller stays the plain
 * {@code invalid_grant} every bad code gets.
 */
@Component
public class AuthorizationCodeReuse {

    private static final Logger LOG = LoggerFactory.getLogger(AuthorizationCodeReuse.class);

    private final RefreshFamilies families;
    private final RevokedAccessTokens revokedAccessTokens;
    private final AuditService audit;
    private final Clock clock;

    public AuthorizationCodeReuse(RefreshFamilies families, RevokedAccessTokens revokedAccessTokens,
            AuditService audit, Clock clock) {
        this.families = families;
        this.revokedAccessTokens = revokedAccessTokens;
        this.audit = audit;
        this.clock = clock;
    }

    /** A used code was presented again: revokes what it produced and, the first time, writes the blocked event. */
    public void detected(UsedCode used) {
        revoke(used.familyId(), used.jti() == null || used.expiresAt() == null ? null
                : new Issued(used.jti(), used.expiresAt()));
        if (used.firstReport()) {
            LOG.warn("Authorization code reuse detected for client {}; what it produced is revoked", used.clientId());
            audit.record(AuditEvent.of(AuditEventType.AUTHORIZATION_CODE_REUSE_DETECTED)
                    .withResult(AuditResult.BLOCKED)
                    .withUser(used.userId())
                    .withClient(used.clientId())
                    .withDetails(used.familyId() == null ? Map.of()
                            : Map.of("family_id", used.familyId().toString())));
        }
    }

    /**
     * The code was presented again while its first use was still being answered: what that first use just issued
     * is revoked before it is handed out (the reuse itself was already reported by {@link #detected}).
     */
    public void revokeJustIssued(UUID familyId, AccessToken token) {
        revoke(familyId, new Issued(token.jti(), token.expiresAt()));
    }

    private void revoke(UUID familyId, Issued accessToken) {
        if (familyId != null) {
            families.revokeFamily(familyId, clock.instant());
        }
        if (accessToken != null) {
            revokedAccessTokens.revoke(accessToken.jti(), accessToken.expiresAt());
        }
    }

    private record Issued(String jti, Instant expiresAt) {
    }
}
