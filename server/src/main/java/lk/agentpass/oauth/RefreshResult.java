package lk.agentpass.oauth;

import java.util.List;

/**
 * Outcome of {@link RefreshTokenService#rotate}.
 */
public sealed interface RefreshResult {

    /**
     * The old token is used up and a new one was issued.
     *
     * @param newToken          the plain new refresh token for the app; never log it
     * @param row               the new row
     * @param accessTokenScopes the scopes for the access token: the requested subset, or all original scopes
     */
    record Rotated(String newToken, RefreshToken row, List<String> accessTokenScopes) implements RefreshResult {

        @Override
        public String toString() {
            return "Rotated[" + row + "]";
        }
    }

    /**
     * Refused. The reason is for logs and tests; the app always gets the same {@code invalid_grant} answer.
     * A return value, not an exception, so the transaction (and a family revocation in it) commits.
     */
    record Rejected(Reason reason) implements RefreshResult {
    }

    enum Reason {
        UNKNOWN,
        WRONG_CLIENT,
        REVOKED,
        EXPIRED,
        REUSED,
        USER_GONE,
        SCOPE_EXCEEDED
    }
}
