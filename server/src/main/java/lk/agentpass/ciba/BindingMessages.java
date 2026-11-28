package lk.agentpass.ciba;

import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The rule for a CIBA {@code binding_message}: the exact words the user reads and approves on their phone, such as
 * "Pay LKR 2,500 to City Pharmacy".
 *
 * <p>Only letters (any language, with their accents and vowel signs), digits, plain spaces and simple punctuation,
 * at most {@value #MAX_LENGTH} characters after trimming. Everything else is refused, not cleaned up: angle
 * brackets and quotes (HTML), line breaks and control characters (fake extra lines), and invisible or
 * direction-changing characters (text that reads differently from what it is). The pages show it as plain text
 * anyway; this rule makes sure what the user sees is all there is.
 */
public final class BindingMessages {

    public static final int MAX_LENGTH = 100;

    private static final Pattern ALLOWED = Pattern.compile("[\\p{L}\\p{M}\\p{Nd} .,:;!?'()\\-/&%+#@]+");

    private BindingMessages() {
    }

    /**
     * @param raw the field as sent; must not be {@code null} or blank (the caller answers that as a missing field)
     * @return the message to store and show, or empty when it breaks the rule
     */
    public static Optional<String> check(String raw) {
        String message = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (message.isEmpty() || message.codePointCount(0, message.length()) > MAX_LENGTH
                || !ALLOWED.matcher(message).matches()) {
            return Optional.empty();
        }
        return Optional.of(message);
    }
}
