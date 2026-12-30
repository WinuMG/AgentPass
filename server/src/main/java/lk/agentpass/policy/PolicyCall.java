package lk.agentpass.policy;

import java.time.Instant;

/**
 * What a policy looks at: the one thing an agent is about to do.
 *
 * @param action the tool, for example {@code book_appointment}
 * @param scope  the scope that tool needs
 * @param at     the time of the call (not of the appointment it books)
 */
public record PolicyCall(String action, String scope, Instant at) {
}
