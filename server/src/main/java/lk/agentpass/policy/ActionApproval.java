package lk.agentpass.policy;

import java.util.Set;

/**
 * A person approves each of these actions on their phone. Only for {@link #SUPPORTED} actions: the person must see the
 * exact details of what they approve ({@code ciba.ApprovalDetails}).
 */
public record ActionApproval(Set<String> actions) implements PolicyRule {

    /** Paying is not here: it needs an approval always, without any policy ({@code agents.AgentRules}). */
    public static final Set<String> SUPPORTED = Set.of("book_appointment");

    public ActionApproval {
        actions = Set.copyOf(actions);
    }

    @Override
    public Effect effectOn(PolicyCall call) {
        return actions.contains(call.action()) ? Effect.REQUIRE_APPROVAL : Effect.ALLOW;
    }

    @Override
    public String reasonCode() {
        return "policy_action_approval";
    }
}
