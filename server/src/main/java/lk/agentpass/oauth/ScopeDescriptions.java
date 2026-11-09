package lk.agentpass.oauth;

import java.util.Map;

/**
 * Plain-word text for each scope, shown on the consent page.
 */
public final class ScopeDescriptions {

    private static final Map<String, String> DESCRIPTIONS = Map.of(
            "openid", "Confirm who you are",
            "profile", "See your name",
            "email", "See your email address",
            "doctors:read", "See the list of doctors");

    private ScopeDescriptions() {
    }

    /** The description, or the scope name itself when there is no text for it yet. */
    public static String describe(String scope) {
        return DESCRIPTIONS.getOrDefault(scope, scope);
    }
}
