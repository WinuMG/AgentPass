package lk.agentpass.policy;

import java.util.Arrays;
import java.util.Optional;

/** The kinds of policy, as the database and the console name them. Each has one {@link PolicyRule}. */
public enum PolicyType {

    /** The agent may not use these scopes: {@link ScopeRestriction}. */
    SCOPE_RESTRICTION,
    /** These actions only between these hours: {@link TimeWindow}. */
    TIME_WINDOW,
    /** A person approves each of these actions: {@link ActionApproval}. */
    ACTION_APPROVAL;

    /** The type with exactly this name; empty for anything else. */
    public static Optional<PolicyType> of(String name) {
        return Arrays.stream(values()).filter(type -> type.name().equals(name)).findFirst();
    }
}
