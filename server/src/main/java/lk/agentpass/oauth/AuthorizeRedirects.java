package lk.agentpass.oauth;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Builds the URLs that send the browser back to the app's {@code redirect_uri}.
 *
 * <p>Values are form-encoded here (RFC 6749, Appendix B) and handed to {@link UriComponentsBuilder} as already
 * encoded. Passing raw values would let a {@code state} such as {@code "{x}"} be read as a URI template variable.
 */
public final class AuthorizeRedirects {

    private AuthorizeRedirects() {
    }

    /** Success: {@code redirect_uri?code=...&state=...}. */
    public static String code(AuthorizationRequest request, String code) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("code", code);
        params.put("state", request.state());
        return build(request.redirectUri(), params);
    }

    /** Error: {@code redirect_uri?error=...&error_description=...&state=...}. */
    public static String error(String redirectUri, String error, String description, String state) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("error", error);
        params.put("error_description", description);
        params.put("state", state);
        return build(redirectUri, params);
    }

    /** Adds the parameters to the registered URI, keeping any query it has; {@code null} values are left out. */
    private static String build(String redirectUri, Map<String, String> params) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(redirectUri);
        params.forEach((name, value) -> {
            if (value != null) {
                builder.queryParam(name, URLEncoder.encode(value, StandardCharsets.UTF_8));
            }
        });
        return builder.build(true).toUriString();
    }
}
