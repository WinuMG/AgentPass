package lk.agentpass.admission;

import java.time.Duration;
import java.util.UUID;
import lk.agentpass.web.FixedWindowCounter;
import lk.agentpass.web.FixedWindowCounter.Window;
import org.springframework.stereotype.Component;

/**
 * Counts what each agent tries, in Redis, so all copies of AgentPass count together. A minute starts with the first
 * call and ends 60 seconds later.
 *
 * <p>Tokens that are already dead are counted apart: whoever holds an old token of an agent must not be able to use up
 * the limit of the agent itself.
 */
@Component
public class AgentCallCounter {

    static final Duration MINUTE = Duration.ofMinutes(1);
    /** So many refusals of dead tokens per agent and minute get a row in the audit log. */
    static final int MAX_DEAD_TOKEN_ROWS = 10;

    private final FixedWindowCounter counters;

    public AgentCallCounter(FixedWindowCounter counters) {
        this.counters = counters;
    }

    /** Counts one more try, whatever will be decided about it. */
    Window count(UUID agentId) {
        return counters.hit(calls(agentId), MINUTE);
    }

    /** True once per minute: for the call that finds the limit passed first. */
    boolean isFirstOver(UUID agentId, Window calls) {
        return counters.increment("agent-calls-over:" + agentId, calls.timeLeft()) == 1;
    }

    /** What the agent tried in the minute that is running; counts nothing. */
    public Window current(UUID agentId) {
        return counters.look(calls(agentId));
    }

    /** Counts one more dead token of this client, and returns how many there were in this minute. */
    long countDeadToken(String clientId) {
        return counters.increment("dead-token-calls:" + clientId, MINUTE);
    }

    private static String calls(UUID agentId) {
        return "agent-calls:" + agentId;
    }
}
