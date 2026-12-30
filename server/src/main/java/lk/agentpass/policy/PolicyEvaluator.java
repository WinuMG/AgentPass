package lk.agentpass.policy;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import lk.agentpass.policy.PolicyRule.Effect;
import org.springframework.stereotype.Component;

/**
 * Puts the policies of one agent together: deny wins over approval, approval wins over allow. Their order does not
 * matter. The check before every tool and the playground both use this, so they cannot disagree.
 */
@Component
public class PolicyEvaluator {

    /** @param policies the policies in force for the agent; none means that no policy has anything against it */
    public Verdict evaluate(List<AppliedPolicy> policies, PolicyCall call) {
        return new Verdict(policies.stream().map(policy -> new Opinion(policy, policy.rule().effectOn(call))).toList());
    }

    /** What one policy said. */
    public record Opinion(AppliedPolicy policy, Effect effect) {
    }

    /** @param opinions what every policy said, in the order given */
    public record Verdict(List<Opinion> opinions) {

        public Verdict {
            opinions = List.copyOf(opinions);
        }

        public Effect effect() {
            return deciding().map(Opinion::effect).orElse(Effect.ALLOW);
        }

        /** The policy that caused a "no" or a "not yet" (the first one, when several agree); empty for "allow". */
        public Optional<Opinion> deciding() {
            Optional<Effect> strongest = opinions.stream().map(Opinion::effect).max(Comparator.naturalOrder())
                    .filter(effect -> effect != Effect.ALLOW);
            return opinions.stream().filter(opinion -> strongest.filter(opinion.effect()::equals).isPresent())
                    .findFirst();
        }
    }
}
