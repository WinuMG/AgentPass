package lk.agentpass.policy;

import java.util.Set;

/** The agent may not use these scopes, whatever it was registered with and whatever the person allowed. */
public record ScopeRestriction(Set<String> scopes) implements PolicyRule {

    public ScopeRestriction {
        scopes = Set.copyOf(scopes);
    }

    @Override
    public Effect effectOn(PolicyCall call) {
        return scopes.contains(call.scope()) ? Effect.DENY : Effect.ALLOW;
    }

    @Override
    public String reasonCode() {
        return "policy_scope_restriction";
    }
}
