package lk.agentpass.keys;

/**
 * A rotation step that cannot run now. The admin API answers 409 with {@link Reason#code()}.
 */
public class KeyRotationException extends RuntimeException {

    private final Reason reason;

    public KeyRotationException(Reason reason) {
        super(reason.message());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    /** Why a step was refused. */
    public enum Reason {
        NEXT_KEY_EXISTS("next_key_exists", "A next key is already waiting; promote it first"),
        NO_NEXT_KEY("no_next_key", "There is no next key; rotate first"),
        NEXT_KEY_TOO_NEW("next_key_too_new",
                "The next key was published too recently: APIs may not have downloaded it yet. "
                        + "Wait, or use force=true if the active key has leaked"),
        NOT_RETIRED("not_retired", "Only a retired key can be deleted");

        private final String code;
        private final String message;

        Reason(String code, String message) {
            this.code = code;
            this.message = message;
        }

        public String code() {
            return code;
        }

        public String message() {
            return message;
        }
    }
}
