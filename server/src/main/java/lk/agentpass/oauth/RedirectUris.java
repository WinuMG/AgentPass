package lk.agentpass.oauth;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Whether a {@code redirect_uri} in an authorization request is one the app registered.
 *
 * <p>Letter by letter, with one exception that OAuth 2.1 (Section 8.4.2, from RFC 8252 Section 7.3) requires: a
 * native app on the user's own computer listens on a port the system picks at each start, so for a registered
 * loopback <em>IP</em> address ({@code http://127.0.0.1} or {@code http://[::1]}) any port is accepted. Everything
 * else must still match exactly: scheme, host, path and query. {@code localhost} is not covered (its name can be
 * pointed elsewhere), and neither is https.
 */
public final class RedirectUris {

    private static final Set<String> LOOPBACK_IPS = Set.of("127.0.0.1", "[::1]");

    private RedirectUris() {
    }

    public static boolean matches(List<String> registered, String requested) {
        if (registered.contains(requested)) {
            return true;
        }
        URI asked = loopbackIp(requested);
        if (asked == null || asked.getRawFragment() != null || asked.getRawUserInfo() != null) {
            return false;
        }
        for (String candidate : registered) {
            URI known = loopbackIp(candidate);
            if (known != null && known.getHost().equals(asked.getHost())
                    && Objects.equals(known.getRawPath(), asked.getRawPath())
                    && Objects.equals(known.getRawQuery(), asked.getRawQuery())
                    && known.getRawFragment() == null && known.getRawUserInfo() == null) {
                return true;
            }
        }
        return false;
    }

    /** The URI when it is plain http to a loopback IP address, else {@code null}. */
    private static URI loopbackIp(String value) {
        try {
            URI uri = new URI(value);
            return "http".equals(uri.getScheme()) && uri.getHost() != null && LOOPBACK_IPS.contains(uri.getHost())
                    ? uri : null;
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
