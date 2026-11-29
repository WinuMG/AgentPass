package lk.agentpass.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lk.agentpass.oauth.ScopeDescriptions;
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

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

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
     */
    public record Api(String uri, String name, @DefaultValue List<String> scopes) {

        public Api {
            String problem = uriProblem(uri);
            if (problem != null) {
                throw new IllegalArgumentException("agentpass.resources: " + uri + ": " + problem);
            }
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("agentpass.resources: " + uri + " needs a name");
            }
            scopes = List.copyOf(scopes);
            if (scopes.isEmpty()) {
                throw new IllegalArgumentException("agentpass.resources: " + uri + " accepts no scope");
            }
            for (String scope : scopes) {
                if (!ScopeDescriptions.supported().contains(scope) || ScopeDescriptions.USER_ONLY.contains(scope)) {
                    throw new IllegalArgumentException("agentpass.resources: " + uri + " cannot accept " + scope);
                }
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

    private static String canonical(String uri) {
        return uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
    }

    /**
     * Why this is not an acceptable API name, or {@code null}: an absolute URL on https (plain http only for this
     * computer), without user name, query or #fragment (RFC 8707, Section 2).
     */
    public static String uriProblem(String value) {
        if (value == null || value.isBlank()) {
            return "an API needs its URL";
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            return "not a valid URL";
        }
        if (!uri.isAbsolute() || uri.getHost() == null) {
            return "must be a full URL such as https://mcp.medibot.local";
        }
        if (uri.getRawFragment() != null || uri.getRawQuery() != null || uri.getRawUserInfo() != null) {
            return "must not have a #fragment, a query or a user name";
        }
        boolean loopbackHttp = "http".equals(uri.getScheme()) && LOOPBACK.contains(uri.getHost());
        if (!"https".equals(uri.getScheme()) && !loopbackHttp) {
            return "must use https (plain http only for localhost)";
        }
        return null;
    }
}
