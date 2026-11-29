package lk.agentpass.admin;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.GrantTypes;
import lk.agentpass.oauth.ScopeDescriptions;

/**
 * What an app registration must look like before it is saved (FR-09). A bad redirect URI is how logins get stolen,
 * so the rules are strict: exact, absolute URLs on https, plain http only for this computer (RFC 8252 loopback).
 */
public final class ClientRules {

    static final Pattern CLIENT_ID = Pattern.compile("[a-z0-9][a-z0-9-]{2,99}");
    /** Ids that are paths of the Admin API ({@code GET /admin/api/clients/options}), so no app may have them. */
    static final Set<String> RESERVED_IDS = Set.of("options");
    /** Client ids of AI agents start with this; apps may not, so an app can never pass for an agent. */
    public static final String AGENT_ID_PREFIX = "agent-";
    /** Client ids of self-registered apps ({@code POST /register}) start with this; admins may not use it. */
    public static final String DYNAMIC_ID_PREFIX = "dyn-";
    static final int MAX_NAME_LENGTH = 200;
    public static final int MAX_REDIRECT_URIS = 10;

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    private ClientRules() {
    }

    /**
     * The problems, field by field; empty when the registration is fine.
     *
     * @param type        {@link Client#TYPE_CONFIDENTIAL} or {@link Client#TYPE_PUBLIC}
     * @param requirePkce whether {@code /authorize} needs PKCE; only a confidential app may be without it
     */
    static Map<String, String> check(String name, String type, List<String> redirectUris, List<String> scopes,
            List<String> grantTypes, boolean requirePkce) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (name == null || name.isBlank()) {
            errors.put("name", "A name is required");
        } else if (name.length() > MAX_NAME_LENGTH) {
            errors.put("name", "At most " + MAX_NAME_LENGTH + " characters");
        }
        boolean confidential = Client.TYPE_CONFIDENTIAL.equals(type);
        if (!confidential && !Client.TYPE_PUBLIC.equals(type)) {
            errors.put("type", "Must be confidential or public");
        } else if (!confidential && !requirePkce) {
            errors.put("requirePkce", "A public app always needs PKCE");
        }

        if (redirectUris.size() > MAX_REDIRECT_URIS) {
            errors.put("redirectUris", "At most " + MAX_REDIRECT_URIS);
        } else if (new HashSet<>(redirectUris).size() != redirectUris.size()) {
            errors.put("redirectUris", "No duplicates");
        }
        for (int i = 0; i < redirectUris.size(); i++) {
            String problem = redirectUriProblem(redirectUris.get(i));
            if (problem != null) {
                errors.put("redirectUris[" + i + "]", problem);
            }
        }

        if (scopes.isEmpty()) {
            errors.put("allowedScopes", "At least one scope");
        } else if (!ScopeDescriptions.supported().containsAll(scopes)) {
            errors.put("allowedScopes", "Allowed: " + String.join(", ", ScopeDescriptions.supported()));
        }

        if (grantTypes.isEmpty()) {
            errors.put("grantTypes", "At least one grant type");
        } else if (!GrantTypes.APP_GRANTS.containsAll(grantTypes)) {
            errors.put("grantTypes", "Allowed: " + String.join(", ", GrantTypes.APP_GRANTS));
        } else if (grantTypes.contains(GrantTypes.AUTHORIZATION_CODE) && redirectUris.isEmpty()) {
            errors.put("redirectUris", "authorization_code needs at least one redirect URI");
        } else if (grantTypes.contains(GrantTypes.CLIENT_CREDENTIALS) && !confidential) {
            errors.put("grantTypes", "client_credentials is only for confidential clients");
        } else if (grantTypes.contains(GrantTypes.REFRESH_TOKEN)
                && !grantTypes.contains(GrantTypes.AUTHORIZATION_CODE)) {
            errors.put("grantTypes", "refresh_token needs authorization_code");
        }
        return errors;
    }

    /** Why this redirect URI is not acceptable, or {@code null}. Also used for agents. */
    public static String redirectUriProblem(String value) {
        if (value == null || value.isBlank() || value.contains("*")) {
            return "Must be one exact URL (no wildcards)";
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            return "Not a valid URL";
        }
        if (!uri.isAbsolute() || uri.getHost() == null) {
            return "Must be a full URL such as https://app.example.com/callback";
        }
        if (uri.getRawFragment() != null) {
            return "Must not contain a #fragment";
        }
        if (uri.getRawUserInfo() != null) {
            return "Must not contain a user name or password";
        }
        boolean loopbackHttp = "http".equals(uri.getScheme()) && LOOPBACK.contains(uri.getHost());
        if (!"https".equals(uri.getScheme()) && !loopbackHttp) {
            return "Must use https (plain http only for localhost)";
        }
        return null;
    }
}
