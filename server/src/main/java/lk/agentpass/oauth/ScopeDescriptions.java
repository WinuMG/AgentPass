package lk.agentpass.oauth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The scopes AgentPass knows, with the plain-word text shown on the consent page. This is the single list: the
 * discovery document publishes {@link #supported()} from here.
 */
public final class ScopeDescriptions {

    public static final String OPENID = "openid";
    public static final String PROFILE = "profile";
    public static final String EMAIL = "email";

    /** Scopes that mean "a person logged in"; a machine (client credentials) can never have them. */
    public static final Set<String> USER_ONLY = Set.of(OPENID, PROFILE, EMAIL);

    private static final Map<String, String> DESCRIPTIONS = ordered(
            OPENID, "Confirm who you are",
            PROFILE, "See your name",
            EMAIL, "See your email address",
            "doctors:read", "See the list of doctors");

    private ScopeDescriptions() {
    }

    /** The description, or the scope name itself when there is no text for it yet. */
    public static String describe(String scope) {
        return DESCRIPTIONS.getOrDefault(scope, scope);
    }

    /** Every known scope, in a stable order. */
    public static List<String> supported() {
        return List.copyOf(DESCRIPTIONS.keySet());
    }

    private static Map<String, String> ordered(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return Collections.unmodifiableMap(map);
    }
}
