package lk.agentpass.delegation;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * The golden rule of Token Exchange (FR-12): a delegated token holds only scopes that are in all three lists, what
 * the user allowed (consent), what the admin allowed (the agent's scopes) and what the agent asks for now. Pure, so
 * it is easy to test.
 */
public final class ScopePolicy {

    private ScopePolicy() {
    }

    /**
     * consent ∩ agentAllowed ∩ requested, in the consent's order. An empty {@code requested} (no {@code scope}
     * parameter) means "everything the other two allow".
     */
    public static Set<String> intersect(Collection<String> consent, Collection<String> agentAllowed,
            Collection<String> requested) {
        Set<String> result = new LinkedHashSet<>();
        for (String scope : consent) {
            if (agentAllowed.contains(scope) && (requested.isEmpty() || requested.contains(scope))) {
                result.add(scope);
            }
        }
        return result;
    }

    /** The first scope asked for that {@code allowed} does not hold, in the order asked. */
    public static Optional<String> firstMissing(Collection<String> requested, Collection<String> allowed) {
        return requested.stream().filter(scope -> !allowed.contains(scope)).findFirst();
    }

    /** The first risky scope asked for, in the order asked: those are approved one action at a time (CIBA). */
    public static Optional<String> riskyAsked(Collection<String> requested, Collection<String> risky) {
        return requested.stream().filter(risky::contains).findFirst();
    }
}
