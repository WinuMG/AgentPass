package lk.agentpass.admission;

import java.time.Duration;

/** What AgentPass says to a {@link ToolCall}: a decision, or "not now, ask again later". */
public sealed interface ToolAnswer permits ToolDecision, ToolAnswer.TooManyCalls {

    /**
     * The agent is over its limit, so nothing was decided and no approval was used up.
     *
     * @param retryAfter how long until the agent's next minute starts
     */
    record TooManyCalls(Duration retryAfter) implements ToolAnswer {
    }
}
