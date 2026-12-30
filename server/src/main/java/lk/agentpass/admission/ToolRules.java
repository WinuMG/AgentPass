package lk.agentpass.admission;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lk.agentpass.admission.ToolDecision.Outcome;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentRules;
import lk.agentpass.policy.AppliedPolicy;
import lk.agentpass.policy.PolicyCall;
import lk.agentpass.policy.PolicyEvaluator;
import lk.agentpass.policy.PolicyEvaluator.Opinion;
import lk.agentpass.policy.PolicyEvaluator.Verdict;
import lk.agentpass.policy.PolicyRule.Effect;
import lk.agentpass.policy.PolicyService;
import org.springframework.stereotype.Component;

/**
 * What the rules say about one action of one agent, before any approval is looked at. Deny wins over approval, approval
 * wins over allow. It only reads, so asking has no effect on anything.
 */
@Component
public class ToolRules {

    private final PolicyService policies;
    private final PolicyEvaluator evaluator;

    public ToolRules(PolicyService policies, PolicyEvaluator evaluator) {
        this.policies = policies;
        this.evaluator = evaluator;
    }

    /**
     * @param outcome    {@code ALLOWED} means "no rule against it", not that the token is good
     * @param reasonCode a short fixed word: which rule decided
     * @param policyId   the policy that decided, or {@code null} when it was not a policy
     */
    public record Ruling(Outcome outcome, String reasonCode, UUID policyId) {
    }

    /**
     * @param agent the agent that acts, or {@code null} for a token that is not an agent's: then no policy counts, and
     *              paying still needs an approval
     * @param scope the scope the action needs
     */
    Ruling judge(Agent agent, String action, String scope, Instant at) {
        List<AppliedPolicy> inForce = agent == null ? List.of() : policies.inForceFor(agent.getId());
        Verdict verdict = evaluator.evaluate(inForce, new PolicyCall(action, scope, at));
        if (verdict.effect() != Effect.DENY && isRisky(agent, scope)) {
            return new Ruling(Outcome.APPROVAL_REQUIRED, "risky_scope", null);
        }
        return verdict.deciding().map(ToolRules::ruling)
                .orElseGet(() -> new Ruling(Outcome.ALLOWED, "allowed", null));
    }

    private static Ruling ruling(Opinion opinion) {
        return new Ruling(opinion.effect() == Effect.DENY ? Outcome.DENIED : Outcome.APPROVAL_REQUIRED,
                opinion.policy().rule().reasonCode(), opinion.policy().id());
    }

    /** Payments always, also for an agent registered before that was a rule; and whatever the agent's owner chose. */
    private static boolean isRisky(Agent agent, String scope) {
        return AgentRules.ALWAYS_RISKY.contains(scope) || agent != null && agent.getRiskyScopes().contains(scope);
    }
}
