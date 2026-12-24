package lk.agentpass.web;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;

/**
 * Which addresses may be registered: one exact https URL, or plain http on this computer (RFC 8252 loopback).
 * Redirect URIs decide where login codes go, and API names decide where a token works, so one rule serves them all.
 */
public final class ExactUrls {

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    private ExactUrls() {
    }

    /**
     * Why this address is not acceptable, or {@code null}.
     *
     * @param example a good address, shown to someone who typed only a part of one
     */
    public static String problem(String value, String example) {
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
            return "Must be a full URL such as " + example;
        }
        if (uri.getRawFragment() != null) {
            return "Must not contain a #fragment";
        }
        if (uri.getRawUserInfo() != null) {
            return "Must not contain a user name or password";
        }
        boolean loopbackHttp = "http".equals(uri.getScheme()) && isLoopback(uri.getHost());
        if (!"https".equals(uri.getScheme()) && !loopbackHttp) {
            return "Must use https (plain http only for localhost)";
        }
        return null;
    }

    /** Whether this host is the computer the browser runs on. */
    public static boolean isLoopback(String host) {
        return host != null && LOOPBACK.contains(host);
    }
}
