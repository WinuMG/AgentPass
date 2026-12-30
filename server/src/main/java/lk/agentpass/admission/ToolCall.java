package lk.agentpass.admission;

import lk.agentpass.ciba.ApprovalDetails;

/**
 * What a trusted API is about to do for an agent.
 *
 * @param token     the token the agent showed the API
 * @param action    the tool, for example {@code pay}
 * @param operation exactly what the tool will do, from the API's own data and never from the agent's words;
 *                  {@code null} when the action has no details
 */
public record ToolCall(String token, String action, ApprovalDetails operation) {

    /** Without the token: it must never reach a log. */
    @Override
    public String toString() {
        return "ToolCall[" + action + "]";
    }
}
