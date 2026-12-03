package lk.agentpass.authn;

/**
 * Names of the HTTP session attributes that describe who is logged in, and the sign-in request in progress. Later
 * features read these: ID tokens need the login time, passkey and TOTP steps set the login method.
 */
public final class SessionKeys {

    /** The logged-in user's id ({@link java.util.UUID}). */
    public static final String USER_ID = "agentpass.userId";

    /** When the user logged in ({@link java.time.Instant}); becomes {@code auth_time} in ID tokens. */
    public static final String AUTH_TIME = "agentpass.authTime";

    /** How the user logged in: {@code "password"} today, {@code "passkey"} from Day 17. */
    public static final String LOGIN_METHOD = "agentpass.loginMethod";

    /** The {@code /authorize?...} path to return to after login ({@link String}); set only by the server. */
    public static final String CONTINUE = "agentpass.continue";

    /**
     * Where a login that did not come from {@code /authorize} should end: {@code "console"} (the admin console) or
     * nothing (the account page). Only ever this word, never an address; see {@link SessionLogin}.
     */
    public static final String LOGIN_TARGET = "agentpass.loginTarget";

    /**
     * When {@code /authorize} last sent the user to log in ({@link java.time.Instant}). An app that asks for a new
     * login ({@code prompt=login}, or a {@code max_age} older than the login) is satisfied by a login made after
     * this; without it the request would send the user back to the login page forever. Used up by the next
     * {@code /authorize} that finds a logged-in user.
     */
    public static final String LOGIN_REQUESTED_AT = "agentpass.loginRequestedAt";

    /** The checked {@code /authorize} request waiting for the user's consent. */
    public static final String PENDING_AUTHORIZATION = "agentpass.pendingAuthorization";

    /** Id of the passkey registration in progress ({@link String}); the ceremony itself is in Redis. */
    public static final String PASSKEY_REGISTRATION = "agentpass.passkeyRegistration";

    /** Id of the passkey login in progress ({@link String}); the ceremony itself is in Redis. */
    public static final String PASSKEY_LOGIN = "agentpass.passkeyLogin";

    /** Id of the passkey confirmation in progress ({@link String}); the ceremony itself is in Redis. */
    public static final String PASSKEY_CONFIRM = "agentpass.passkeyConfirm";

    /**
     * When the logged-in user last confirmed with their own passkey ({@link java.time.Instant}). A risky approval
     * needs one no older than 5 minutes, and uses it up.
     */
    public static final String PASSKEY_CONFIRMED_AT = "agentpass.passkeyConfirmedAt";

    /** A login waiting for its TOTP code ({@link MfaPending}); the session is not logged in meanwhile. */
    public static final String MFA_PENDING = "agentpass.mfaPending";

    /** A two-step setup waiting for its first code ({@code totp.PendingTotpSetup}), holding the new secret. */
    public static final String TOTP_PENDING = "agentpass.totpPending";

    private SessionKeys() {
    }
}
