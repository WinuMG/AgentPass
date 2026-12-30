package lk.agentpass.config;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.web.ExactUrls;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The APIs (resource servers) AgentPass issues tokens for: {@code agentpass.resources} in {@code application.yml}.
 *
 * <p>A client names one with the {@code resource} parameter (RFC 8707); the token's {@code aud} is then that API, and
 * it holds only scopes the API accepts. Every API must refuse tokens whose {@code aud} is not its own name, so a
 * token for the MediBot tools works nowhere else. A bad entry stops the server from starting.
 *
 * @param resources the known APIs
 */
@ConfigurationProperties(prefix = "agentpass")
public record ResourceServers(@DefaultValue List<Api> resources) {

    public ResourceServers {
        resources = List.copyOf(resources);
        Set<String> seen = new HashSet<>();
        for (Api api : resources) {
            if (!seen.add(canonical(api.uri()))) {
                throw new IllegalArgumentException("agentpass.resources lists " + api.uri() + " twice");
            }
        }
    }

    /**
     * One API.
     *
     * @param uri    its name, the resource indicator ({@code https://mcp.medibot.local}); exactly what goes in
     *               {@code aud}
     * @param name   what users see on the consent page ("MediBot tools")
     * @param scopes the scopes it accepts; never {@code openid}, {@code profile} or {@code email} (those are about the
     *               login, not an API)
     * @param clientId optional: the client this API itself logs in with. When set, only that client can use up a
     *               single-use token for this API at {@code /introspect}; empty means any trusted API can
     * @param actions what can be done at this API and the scope each needs (the MediBot tools); an action that is not
     *               listed is refused at {@code /internal/api/tool-authorizations}
     */
    public record Api(String uri, String name, @DefaultValue List<String> scopes, String clientId,
            @DefaultValue List<Action> actions) {

        public Api {
            String problem = uriProblem(uri);
            if (problem != null) {
                throw new IllegalArgumentException("agentpass.resources: " + uri + ": " + problem);
            }
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("agentpass.resources: " + uri + " needs a name");
            }
            clientId = clientId == null || clientId.isBlank() ? null : clientId.strip();
            scopes = List.copyOf(scopes);
            if (scopes.isEmpty()) {
                throw new IllegalArgumentException("agentpass.resources: " + uri + " accepts no scope");
            }
            for (String scope : scopes) {
                if (!ScopeDescriptions.supported().contains(scope) || ScopeDescriptions.USER_ONLY.contains(scope)) {
                    throw new IllegalArgumentException("agentpass.resources: " + uri + " cannot accept " + scope);
                }
            }
            actions = List.copyOf(actions);
            Set<String> names = new HashSet<>();
            for (Action action : actions) {
                if (!scopes.contains(action.scope())) {
                    throw new IllegalArgumentException("agentpass.resources: " + uri + " does not accept the scope of "
                            + action.name());
                }
                if (!names.add(action.name())) {
                    throw new IllegalArgumentException("agentpass.resources: " + uri + " lists " + action.name()
                            + " twice");
                }
            }
        }

        /** The scope a token needs for this action; empty for an action this API does not have. */
        public Optional<String> scopeOf(String action) {
            return actions.stream().filter(known -> known.name().equals(action)).map(Action::scope).findFirst();
        }
    }

    /** One action at an API, for example the tool {@code pay}, and the scope it needs. */
    public record Action(String name, String scope) {

        private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,63}");

        public Action {
            if (name == null || !NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("agentpass.resources: an action needs a name like book_appointment");
            }
        }
    }

    /** The API with this name, compared exactly (one trailing slash aside); empty for an unknown one. */
    public Optional<Api> find(String uri) {
        if (uri == null || uri.isEmpty()) {
            return Optional.empty();
        }
        String wanted = canonical(uri);
        return resources.stream().filter(api -> canonical(api.uri()).equals(wanted)).findFirst();
    }

    /** True when {@code clientId} may use up a single-use token made for this audience. */
    public boolean mayUseUp(String clientId, List<String> audience) {
        return audience.stream().map(this::find).flatMap(Optional::stream)
                .allMatch(api -> api.clientId() == null || api.clientId().equals(clientId));
    }

    private static String canonical(String uri) {
        return uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
    }

    /** Why this is not an acceptable API name, or {@code null}: {@link ExactUrls}, and no query (RFC 8707, 2). */
    private static String uriProblem(String value) {
        String problem = ExactUrls.problem(value, "https://mcp.medibot.local");
        if (problem == null && URI.create(value).getRawQuery() != null) {
            return "Must not contain a query";
        }
        return problem;
    }
}
