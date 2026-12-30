package lk.agentpass.agents;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * "May this client act now?" for every place a client is used. A client that is not an agent is not affected.
 * An agent's client may act only while the agent {@link Agent#isUsable is usable} and its owner's account is
 * still active: the owner is the one who answers for it.
 *
 * <p>Most clients are not agents, and every token request asks. "This client is not an agent" is therefore remembered
 * for a short while (Day 53): a client never becomes an agent later (agent client ids are new and reserved,
 * {@code agent-...}), and {@link AgentCacheEvictor} forgets the answer whenever an agent is saved anyway. An agent's
 * own state (suspended, expired, owner disabled) is never cached: it is read every time, so it works at once.
 */
@Component
public class AgentAccess {

    private final AgentRepository agents;
    private final UserRepository users;
    private final Clock clock;
    private final Cache<String, Boolean> notAgents = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(5))
            .build();

    public AgentAccess(AgentRepository agents, UserRepository users, Clock clock) {
        this.agents = agents;
        this.users = users;
        this.clock = clock;
    }

    /**
     * The agent behind this client, if any (usable or not). Not one transaction on purpose: a client known not to be an
     * agent is answered from memory without taking a database connection.
     */
    public Optional<Agent> agentOf(String clientId) {
        if (notAgents.getIfPresent(clientId) != null) {
            return Optional.empty();
        }
        Optional<Agent> agent = agents.findByClientId(clientId);
        if (agent.isEmpty()) {
            notAgents.put(clientId, Boolean.TRUE);
        }
        return agent;
    }

    /** True for an agent's client whose agent may not act now; false for every other client. */
    public boolean isBlocked(String clientId) {
        return agentOf(clientId).map(agent -> !mayAct(agent)).orElse(false);
    }

    /** Called when an agent is saved: its client is an agent from now on. */
    void agentSaved(String clientId) {
        notAgents.invalidate(clientId);
    }

    /** The agent is usable now and its owner's account is active. */
    public boolean mayAct(Agent agent) {
        return mayActAt(agent, clock.instant());
    }

    /** The same for another moment: a suspended agent stays suspended, but one that ends before then may not act. */
    public boolean mayActAt(Agent agent, Instant at) {
        return agent.isUsable(at) && users.existsByIdAndDisabledFalse(agent.getOwnerUserId());
    }

    /** Who answers for the agent, as the consent page shows it ({@code null} if the account is gone). */
    @Transactional(readOnly = true)
    public String ownerEmail(Agent agent) {
        return users.findById(agent.getOwnerUserId()).map(User::getEmail).orElse(null);
    }
}
