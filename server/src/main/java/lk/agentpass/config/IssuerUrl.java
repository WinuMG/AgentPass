package lk.agentpass.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;

/**
 * Rules for {@code agentpass.issuer} (OIDC Discovery Section 3, RFC 8414 Section 2): the {@code iss} of every token
 * and the base of every published URL, so a wrong value must stop the server at startup.
 */
public final class IssuerUrl {

    private static final Set<String> DEV_HOSTS = Set.of("localhost", "127.0.0.1");

    private IssuerUrl() {
    }

    /**
     * @return the issuer unchanged when it is valid
     * @throws IllegalArgumentException naming the broken rule
     */
    public static String requireValid(String issuer) {
        if (issuer == null || issuer.isBlank()) {
            throw invalid(issuer, "it is empty");
        }
        URI uri;
        try {
            uri = new URI(issuer);
        } catch (URISyntaxException e) {
            throw invalid(issuer, "it is not a valid URL");
        }
        if (!uri.isAbsolute() || uri.getHost() == null) {
            throw invalid(issuer, "it must be an absolute URL with a host");
        }
        boolean devHttp = "http".equals(uri.getScheme()) && DEV_HOSTS.contains(uri.getHost());
        if (!"https".equals(uri.getScheme()) && !devHttp) {
            throw invalid(issuer, "it must use https (plain http only for localhost)");
        }
        if (uri.getRawUserInfo() != null) {
            throw invalid(issuer, "it must not contain user info");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw invalid(issuer, "it must not have a query or a fragment");
        }
        if (issuer.endsWith("/")) {
            throw invalid(issuer, "it must not end with '/'");
        }
        return issuer;
    }

    private static IllegalArgumentException invalid(String issuer, String rule) {
        return new IllegalArgumentException("agentpass.issuer '" + issuer + "' is invalid: " + rule);
    }
}
