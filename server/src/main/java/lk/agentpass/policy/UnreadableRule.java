package lk.agentpass.policy;

/** A policy whose settings cannot be read. Nobody knows what it was meant to stop, so it stops everything. */
public record UnreadableRule() implements PolicyRule {

    @Override
    public Effect effectOn(PolicyCall call) {
        return Effect.DENY;
    }

    @Override
    public String reasonCode() {
        return "policy_unreadable";
    }
}
