package lk.agentpass.policy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A policy as it is stored (table {@code policies}).
 *
 * @param config       the settings of its type, as saved
 * @param appliesToAll for every agent, also ones registered later; then {@code agents} is empty
 * @param agents       the agents it is for
 * @param version      goes up with every change; a change names the version it is based on
 */
public record Policy(UUID id, String name, PolicyType type, JsonNode config, boolean appliesToAll,
        List<Subject> agents, boolean enabled, long version, Instant createdAt, Instant updatedAt) {

    public Policy {
        agents = List.copyOf(agents);
    }

    Policy withAgents(List<Subject> subjects) {
        return new Policy(id, name, type, config, appliesToAll, subjects, enabled, version, createdAt, updatedAt);
    }

    /** What it does. Settings that cannot be read stop everything ({@link UnreadableRule}). */
    public PolicyRule rule() {
        return PolicyConfig.read(type, config) instanceof PolicyConfig.Read.Valid valid ? valid.rule()
                : new UnreadableRule();
    }

    /** False when the settings make no sense, for example after somebody changed them in the database. */
    public boolean readable() {
        return !(rule() instanceof UnreadableRule);
    }

    /** An agent the policy is for. */
    public record Subject(UUID id, String name) {
    }
}
