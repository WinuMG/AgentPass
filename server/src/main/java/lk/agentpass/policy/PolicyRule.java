package lk.agentpass.policy;

/**
 * What one policy says about one call. Each {@link PolicyType} is one small class that knows only its own settings;
 * {@link PolicyEvaluator} puts their answers together, so no rule knows of another.
 */
public sealed interface PolicyRule permits ScopeRestriction, TimeWindow, ActionApproval, UnreadableRule {

    /** What this rule wants for the call. */
    Effect effectOn(PolicyCall call);

    /** The short fixed word for the audit log and the caller, when this rule decides. */
    String reasonCode();

    /** From weak to strong: the strongest answer wins. */
    enum Effect {
        /** Nothing against it. A rule can say no more than this: it never gives a permission. */
        ALLOW,
        /** Only after a person approved exactly this action. */
        REQUIRE_APPROVAL,
        /** Never, also not with an approval. */
        DENY
    }
}
