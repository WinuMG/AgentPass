package lk.agentpass.authn;

/**
 * Names of the HTTP session attributes that describe who is logged in. Later features read these: ID tokens need
 * the login time, passkey and TOTP steps set the login method.
 */
public final class SessionKeys {

    /** The logged-in user's id ({@link java.util.UUID}). */
    public static final String USER_ID = "agentpass.userId";

    /** When the user logged in ({@link java.time.Instant}); becomes {@code auth_time} in ID tokens. */
    public static final String AUTH_TIME = "agentpass.authTime";

    /** How the user logged in: {@code "password"} today, {@code "passkey"} from Day 17. */
    public static final String LOGIN_METHOD = "agentpass.loginMethod";

    private SessionKeys() {
    }
}
