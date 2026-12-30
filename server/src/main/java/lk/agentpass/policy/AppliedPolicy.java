package lk.agentpass.policy;

import java.util.UUID;

/** A policy that is in force for an agent, ready to be asked. */
public record AppliedPolicy(UUID id, String name, PolicyType type, PolicyRule rule) {
}
