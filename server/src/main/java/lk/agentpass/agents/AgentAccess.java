package lk.agentpass.agents;

import java.time.Clock;
import java.util.Optional;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * "May this client act now?" for every place a client is used. A client that is not an agent is not affected.
 * An agent's client may act only while the agent {@link Agent#isUsable is usable} and its owner's account is
 * still active: the owner is the one who answers for it.
 */
@Component
public class AgentAccess {

    private final AgentRepository agents;
    private final UserRepository users;
    private final Clock clock;

    public AgentAccess(AgentRepository agents, UserRepository users, Clock clock) {
        this.agents = agents;
        this.users = users;
        this.clock = clock;
    }

    /** The agent behind this client, if any (usable or not). */
    @Transactional(readOnly = true)
    public Optional<Agent> agentOf(String clientId) {
        return agents.findByClientId(clientId);
    }

    /** True for an agent's client whose agent may not act now; false for every other client. */
    @Transactional(readOnly = true)
    public boolean isBlocked(String clientId) {
        return agents.findByClientId(clientId).map(agent -> !mayAct(agent)).orElse(false);
    }

    /** The agent is usable now and its owner's account is active. */
    public boolean mayAct(Agent agent) {
        return agent.isUsable(clock.instant()) && users.existsByIdAndDisabledFalse(agent.getOwnerUserId());
    }

    /** Who answers for the agent, as the consent page shows it ({@code null} if the account is gone). */
    @Transactional(readOnly = true)
    public String ownerEmail(Agent agent) {
        return users.findById(agent.getOwnerUserId()).map(User::getEmail).orElse(null);
    }
}
