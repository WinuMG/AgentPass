package lk.agentpass.web;

import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Text that someone outside AgentPass chose and a user is shown as a fact: what an agent asks to do (CIBA binding
 * message), what a self-registered app calls itself. Only letters (any language, with their accents and vowel
 * signs), digits, plain spaces and simple punctuation ({@code . , : ; ! ? ' ( ) - / & % + # @}).
 *
 * <p>Anything else is refused, not cleaned up: angle brackets and quotes (HTML), line breaks and control characters
 * (fake extra lines), invisible or direction-changing characters (text that reads differently from what it is).
 * The pages show such text as plain text anyway; this rule makes sure what the user sees is all there is.
 */
public final class PlainText {

    private static final Pattern ALLOWED = Pattern.compile("[\\p{L}\\p{M}\\p{Nd} .,:;!?'()\\-/&%+#@]+");

    private PlainText() {
    }

    /**
     * @param raw       the text as sent (not {@code null})
     * @param maxLength the most characters (code points) allowed after trimming
     * @return the text, trimmed and in NFC form, or empty when it is blank or breaks the rule
     */
    public static Optional<String> check(String raw, int maxLength) {
        String text = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (text.isEmpty() || text.codePointCount(0, text.length()) > maxLength || !ALLOWED.matcher(text).matches()) {
            return Optional.empty();
        }
        return Optional.of(text);
    }
}
