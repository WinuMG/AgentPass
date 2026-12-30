package lk.agentpass.admission;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.admission.ToolDecision.Outcome;
import lk.agentpass.admission.ToolRules.Ruling;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentRepository;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.config.ResourceServers.Api;
import org.springframework.stereotype.Service;

/**
 * "What would happen if ...", for the playground: whether an agent could do something at some moment, when a person has
 * allowed it all that it may ask for. The rules are the ones of the real check ({@link ToolRules}), so both always say
 * the same. It only reads: no token, no approval, no audit row, and the agent's limit does not count it.
 */
@Service
public class ToolSimulator {

    private final AgentRepository agents;
    private final AgentAccess access;
    private final ResourceServers resources;
    private final ToolRules rules;

    public ToolSimulator(AgentRepository agents, AgentAccess access, ResourceServers resources, ToolRules rules) {
        this.agents = agents;
        this.access = access;
        this.resources = resources;
        this.rules = rules;
    }

    /** Whether some API has this action. */
    public boolean knows(String action) {
        return !apisWith(action).isEmpty();
    }

    /** Empty when there is no such agent. An action nobody knows is refused, like in the real check. */
    public Optional<Ruling> simulate(UUID agentId, String action, Instant at) {
        return agents.findById(agentId).map(agent -> judge(agent, action, at));
    }

    private Ruling judge(Agent agent, String action, Instant at) {
        if (!access.mayActAt(agent, at)) {
            return denied(ToolAuthorizationService.TOKEN_INACTIVE);
        }
        List<Api> apis = apisWith(action);
        if (apis.isEmpty()) {
            return denied("unknown_action");
        }
        // Without the API or the permission it never gets a token that this tool accepts.
        Optional<String> scope = apis.stream().filter(api -> agent.allowsResource(api.uri()))
                .flatMap(api -> api.scopeOf(action).stream()).filter(agent.getAllowedScopes()::contains).findFirst();
        return scope.map(needed -> rules.judge(agent, action, needed, at))
                .orElseGet(() -> denied("insufficient_scope"));
    }

    private List<Api> apisWith(String action) {
        return resources.resources().stream().filter(api -> api.scopeOf(action).isPresent()).toList();
    }

    private static Ruling denied(String reason) {
        return new Ruling(Outcome.DENIED, reason, null);
    }
}
