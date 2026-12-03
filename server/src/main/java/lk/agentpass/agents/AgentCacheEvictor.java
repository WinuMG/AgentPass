package lk.agentpass.agents;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Tells {@link AgentAccess} whenever an agent is saved or deleted through JPA, so "this client is not an agent" is
 * never remembered wrongly. {@link AgentAccess} is looked up when an event happens, not when this listener is made
 * (it needs the repository, which needs the JPA set-up that creates this listener).
 */
@Component
public class AgentCacheEvictor {

    private final ObjectProvider<AgentAccess> access;

    public AgentCacheEvictor(ObjectProvider<AgentAccess> access) {
        this.access = access;
    }

    @PostPersist
    @PostUpdate
    @PostRemove
    void changed(Agent agent) {
        access.getObject().agentSaved(agent.getClientId());
    }
}
