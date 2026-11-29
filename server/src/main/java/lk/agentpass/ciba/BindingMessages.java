package lk.agentpass.ciba;

import java.util.Optional;
import lk.agentpass.web.PlainText;

/**
 * The rule for a CIBA {@code binding_message}: the exact words the user reads and approves on their phone, such as
 * "Pay LKR 2,500 to City Pharmacy". At most {@value #MAX_LENGTH} characters of {@link PlainText}: plain words only,
 * so what the user sees is all there is.
 */
public final class BindingMessages {

    public static final int MAX_LENGTH = 100;

    private BindingMessages() {
    }

    /**
     * @param raw the field as sent; must not be {@code null} or blank (the caller answers that as a missing field)
     * @return the message to store and show, or empty when it breaks the rule
     */
    public static Optional<String> check(String raw) {
        return PlainText.check(raw, MAX_LENGTH);
    }
}
