package lk.agentpass.oauth;

import java.time.Clock;
import java.util.Optional;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cancels a token on an app's request (RFC 7009, FR-16): a refresh token takes its whole family with it, an access
 * token goes on the deny-list until it would have expired. A token that is unknown, already dead or belongs to
 * another client is left alone, and the caller learns nothing about it.
 */
@Service
public class RevocationService {

    static final String HINT_ACCESS_TOKEN = "access_token";

    private static final Logger LOG = LoggerFactory.getLogger(RevocationService.class);

    private final RefreshTokenRepository refreshTokens;
    private final AccessTokenVerifier verifier;
    private final RevokedAccessTokens revokedAccessTokens;
    private final Clock clock;

    public RevocationService(RefreshTokenRepository refreshTokens, AccessTokenVerifier verifier,
            RevokedAccessTokens revokedAccessTokens, Clock clock) {
        this.refreshTokens = refreshTokens;
        this.verifier = verifier;
        this.revokedAccessTokens = revokedAccessTokens;
        this.clock = clock;
    }

    /**
     * @param hint the app's {@code token_type_hint}, or {@code null}; it only decides what to try first
     *             (RFC 7009, Section 2.1: the search is extended when the hint is wrong)
     */
    @Transactional
    public void revoke(String token, Client client, String hint) {
        if (HINT_ACCESS_TOKEN.equals(hint)) {
            if (!revokeAccessToken(token, client)) {
                revokeRefreshToken(token, client);
            }
        } else if (!revokeRefreshToken(token, client)) {
            revokeAccessToken(token, client);
        }
    }

    /** @return whether the token was a refresh token (of any client) */
    private boolean revokeRefreshToken(String token, Client client) {
        Optional<RefreshToken> found = refreshTokens.findByTokenHash(ClientSecrets.hash(token));
        if (found.isEmpty()) {
            return false;
        }
        RefreshToken row = found.get();
        if (row.getClientId().equals(client.getId()) && row.getRevokedAt() == null) {
            int revoked = refreshTokens.revokeFamily(row.getFamilyId(), clock.instant());
            LOG.info("Refresh token family {} of client {} revoked on request ({} tokens)", row.getFamilyId(),
                    client.getId(), revoked);
            // TODO(audit, week 5): record token.revoked
        }
        return true;
    }

    /** @return whether the token was a live access token of this client */
    private boolean revokeAccessToken(String token, Client client) {
        if (!(verifier.verify(token) instanceof Verified verified)
                || !verified.token().clientId().equals(client.getId())) {
            // Not ours, forged, or already expired or revoked: nothing to do.
            return false;
        }
        revokedAccessTokens.revoke(verified.token().jti(), verified.token().expiresAt());
        LOG.info("Access token {} of client {} revoked on request", verified.token().jti(), client.getId());
        return true;
    }
}
