package lk.agentpass.oauth;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.agentpass.config.AgentPassProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Builds the URLs that send the browser back to the app's {@code redirect_uri}. Every answer carries
 * {@code iss} (RFC 9207), so an app talking to several servers can tell which one answered (mix-up attacks).
 *
 * <p>Values are form-encoded here (RFC 6749, Appendix B) and handed to {@link UriComponentsBuilder} as already
 * encoded. Passing raw values would let a {@code state} such as {@code "{x}"} be read as a URI template variable.
 */
@Component
public final class AuthorizeRedirects {

    private final String issuer;

    @Autowired
    public AuthorizeRedirects(AgentPassProperties properties) {
        this(properties.issuer());
    }

    AuthorizeRedirects(String issuer) {
        this.issuer = issuer;
    }

    /** Success: {@code redirect_uri?code=...&state=...&iss=...}. */
    public String code(AuthorizationRequest request, String code) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("code", code);
        params.put("state", request.state());
        params.put("iss", issuer);
        return build(request.redirectUri(), params);
    }

    /** Error: {@code redirect_uri?error=...&error_description=...&state=...&iss=...}. */
    public String error(String redirectUri, String error, String description, String state) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("error", error);
        params.put("error_description", description);
        params.put("state", state);
        params.put("iss", issuer);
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
