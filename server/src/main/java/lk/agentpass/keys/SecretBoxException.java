package lk.agentpass.keys;

/**
 * An encrypted value could not be opened. Never carries the data or the key.
 */
public class SecretBoxException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SecretBoxException(String message) {
        super(message);
    }
}
