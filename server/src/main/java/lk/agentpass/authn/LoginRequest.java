package lk.agentpass.authn;

/**
 * JSON body of {@code POST /api/auth/login}. Missing fields become empty strings.
 *
 * @param email    as typed by the user
 * @param password as typed by the user; never logged
 */
public record LoginRequest(String email, String password) {

    /** Turns missing fields into empty strings. */
    public LoginRequest {
        email = email == null ? "" : email;
        password = password == null ? "" : password;
    }

    /** Never prints the password. */
    @Override
    public String toString() {
        return "LoginRequest[email=" + email + "]";
    }
}
