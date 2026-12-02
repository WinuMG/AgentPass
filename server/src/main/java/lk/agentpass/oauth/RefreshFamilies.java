package lk.agentpass.oauth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The one way to end refresh token families: a reused token, {@code /revoke}, a disabled user, a revoked agent
 * consent, a reused authorization code.
 *
 * <p>Ending a family also stops the access tokens issued with it (each row remembers its access token's {@code jti},
 * V12): they go on the deny-list ({@link RevokedAccessTokens}), so {@code /userinfo}, {@code /introspect} and Token
 * Exchange refuse them at once instead of up to 15 minutes later. APIs that only check signatures locally still
 * accept them until they expire; that is what short lifetimes are for.
 *
 * <p>The deny-list is written only after the database has committed (at once when there is no transaction): a
 * rolled-back revocation must not stop tokens whose family is still valid. If Redis fails then, the family is still
 * revoked in the database and only its access tokens live on until they expire, as before V12.
 */
@Component
public class RefreshFamilies {

    private static final Logger LOG = LoggerFactory.getLogger(RefreshFamilies.class);

    private final RefreshTokenRepository tokens;
    private final RevokedAccessTokens revokedAccessTokens;

    public RefreshFamilies(RefreshTokenRepository tokens, RevokedAccessTokens revokedAccessTokens) {
        this.tokens = tokens;
        this.revokedAccessTokens = revokedAccessTokens;
    }

    /** Ends one family; returns how many refresh tokens it cancelled. */
    @Transactional
    public int revokeFamily(UUID familyId, Instant now) {
        List<RefreshToken> live = tokens.findLiveAccessTokensOfFamily(familyId, now);
        int revoked = tokens.revokeFamily(familyId, now);
        denyAfterCommit(live);
        return revoked;
    }

    /** Ends every family of a user, at every client (an admin disabled the account). */
    @Transactional
    public int revokeAllForUser(UUID userId, Instant now) {
        List<RefreshToken> live = tokens.findLiveAccessTokensOfUser(userId, now);
        int revoked = tokens.revokeAllForUser(userId, now);
        denyAfterCommit(live);
        return revoked;
    }

    /** Ends every family of a user at one client (a revoked agent consent). */
    @Transactional
    public int revokeAllForUserAndClient(UUID userId, String clientId, Instant now) {
        List<RefreshToken> live = tokens.findLiveAccessTokensOfUserAndClient(userId, clientId, now);
        int revoked = tokens.revokeAllForUserAndClient(userId, clientId, now);
        denyAfterCommit(live);
        return revoked;
    }

    private void denyAfterCommit(List<RefreshToken> rows) {
        if (rows.isEmpty()) {
            return;
        }
        List<AccessTokenId> ids = rows.stream()
                .map(row -> new AccessTokenId(row.getAccessTokenJti(), row.getAccessTokenExpiresAt()))
                .toList();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deny(ids);
                }
            });
        } else {
            deny(ids);
        }
    }

    private void deny(List<AccessTokenId> ids) {
        for (AccessTokenId id : ids) {
            try {
                revokedAccessTokens.revoke(id.jti(), id.expiresAt());
            } catch (DataAccessException e) {
                // The family is revoked in the database already; this access token lives until it expires.
                LOG.warn("Could not deny-list access token {} ({})", id.jti(), e.getClass().getSimpleName());
            }
        }
    }

    private record AccessTokenId(String jti, Instant expiresAt) {
    }
}
