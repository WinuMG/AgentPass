package lk.agentpass.admission;

import java.util.Locale;

/**
 * AgentPass's answer to one {@link ToolCall}. It counts for that one call only.
 *
 * @param reasonCode a short fixed word: which rule decided
 * @param jti        the token the answer is about, so the API can see that it is about its own question; {@code null}
 *                   for a token AgentPass did not make
 */
public record ToolDecision(Outcome outcome, String reasonCode, String jti) implements ToolAnswer {

    /** What the API must do now. */
    public enum Outcome {
        /** Act, once. */
        ALLOWED,
        /** Do nothing. */
        DENIED,
        /** Do nothing yet: a person must approve exactly this action first. */
        APPROVAL_REQUIRED;

        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
