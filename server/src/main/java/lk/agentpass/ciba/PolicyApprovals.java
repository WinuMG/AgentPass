package lk.agentpass.ciba;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import lk.agentpass.agents.Agent;
import lk.agentpass.config.ResourceServers.Api;
import lk.agentpass.policy.AppliedPolicy;
import lk.agentpass.policy.PolicyCall;
import lk.agentpass.policy.PolicyRule.Effect;
import lk.agentpass.policy.PolicyService;
import org.springframework.stereotype.Component;

/** Whether a policy asks for a person's approval for something the agent could otherwise do without one. */
@Component
class PolicyApprovals {

    private final PolicyService policies;
    private final Clock clock;

    PolicyApprovals(PolicyService policies, Clock clock) {
        this.policies = policies;
        this.clock = clock;
    }

    /** True when one of these scopes opens an action at this API that needs an approval now. */
    boolean anyNeeded(Agent agent, Api api, Set<String> scopes) {
        List<AppliedPolicy> inForce = policies.inForceFor(agent.getId());
        return api.actions().stream().filter(action -> scopes.contains(action.scope()))
                .map(action -> new PolicyCall(action.name(), action.scope(), clock.instant()))
                .anyMatch(call -> inForce.stream()
                        .anyMatch(policy -> policy.rule().effectOn(call) == Effect.REQUIRE_APPROVAL));
    }
}
