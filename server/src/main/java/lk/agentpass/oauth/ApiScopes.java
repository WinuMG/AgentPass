package lk.agentpass.oauth;

import java.util.Collection;
import java.util.List;
import lk.agentpass.config.ResourceServers.Api;

/**
 * Which scopes go into a token for one API (RFC 8707). The rule is the same everywhere ({@code /authorize},
 * {@code /token}, Token Exchange, CIBA): {@code openid}, {@code profile} and {@code email} are about the login, so
 * they stay off a token for an API without a word; any other scope the API does not accept is refused, never
 * quietly dropped, so a client's mistake (or probing) shows.
 */
public final class ApiScopes {

    private ApiScopes() {
    }

    /** The outcome: the token's scopes, or the OAuth error to answer. */
    public sealed interface Result {
        record Granted(List<String> scopes) implements Result {
        }

        record Refused(String error, String description) implements Result {
        }
    }

    /**
     * @param api    the API the token is for
     * @param scopes the scopes asked for or allowed, in the order they should appear
     */
    public static Result limit(Api api, Collection<String> scopes) {
        List<String> forApi = scopes.stream().filter(scope -> !ScopeDescriptions.USER_ONLY.contains(scope))
                .distinct().toList();
        List<String> refused = forApi.stream().filter(scope -> !api.scopes().contains(scope)).toList();
        if (!refused.isEmpty()) {
            return new Result.Refused("invalid_scope", api.uri() + " does not accept: " + String.join(" ", refused));
        }
        if (forApi.isEmpty()) {
            return new Result.Refused("invalid_scope", "Ask for at least one scope that " + api.uri() + " accepts");
        }
        return new Result.Granted(forApi);
    }
}
