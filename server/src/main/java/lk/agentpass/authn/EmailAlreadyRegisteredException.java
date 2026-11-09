package lk.agentpass.authn;

import java.io.Serial;

/**
 * Thrown when someone signs up with an email address that already has an account.
 */
public class EmailAlreadyRegisteredException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public EmailAlreadyRegisteredException() {
        super("Email already registered");
    }

    public EmailAlreadyRegisteredException(Throwable cause) {
        super("Email already registered", cause);
    }
}
