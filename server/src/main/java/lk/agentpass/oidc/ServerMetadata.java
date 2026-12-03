package lk.agentpass.oidc;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.config.IssuerUrl;
import lk.agentpass.oauth.GrantTypes;
import lk.agentpass.oauth.ScopeDescriptions;
import org.springframework.stereotype.Component;

/**
 * The one description of this server, published as OIDC Discovery and RFC 8414 metadata (FR-04).
 *
 * <p>Every URL is the configured issuer plus a path, never the request's Host header, which a client controls.
 * Only what is implemented today is listed: libraries trust this document. Every new endpoint (revoke, introspect,
 * register, CIBA) and grant type (refresh_token, token exchange) is added here on the day it is built.
 */
@Component
public class ServerMetadata {

    static final List<String> CLAIMS_SUPPORTED = List.of(
            "sub", "iss", "aud", "exp", "iat", "auth_time", "nonce", "at_hash", "email", "email_verified");

    private final Map<String, Object> document;

    public ServerMetadata(AgentPassProperties properties) {
        this.document = build(properties.issuer());
    }

    /** The metadata document (unmodifiable, stable key order). */
    public Map<String, Object> document() {
        return document;
    }

    static Map<String, Object> build(String issuer) {
        IssuerUrl.requireValid(issuer);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("issuer", issuer);
        metadata.put("authorization_endpoint", issuer + "/authorize");
        metadata.put("token_endpoint", issuer + "/token");
        metadata.put("userinfo_endpoint", issuer + "/userinfo");
        metadata.put("jwks_uri", issuer + "/jwks.json");
        metadata.put("revocation_endpoint", issuer + "/revoke");
        metadata.put("introspection_endpoint", issuer + "/introspect");
        // RFC 7591: apps (MCP clients) may register themselves, with a reduced set of scopes and grants.
        metadata.put("registration_endpoint", issuer + "/register");
        metadata.put("scopes_supported", ScopeDescriptions.supported());
        metadata.put("response_types_supported", List.of("code"));
        metadata.put("response_modes_supported", List.of("query"));
        metadata.put("grant_types_supported", GrantTypes.SUPPORTED);
        metadata.put("subject_types_supported", List.of("public"));
        metadata.put("id_token_signing_alg_values_supported", List.of("ES256"));
        metadata.put("token_endpoint_auth_methods_supported",
                List.of("client_secret_basic", "client_secret_post", "none"));
        metadata.put("revocation_endpoint_auth_methods_supported",
                List.of("client_secret_basic", "client_secret_post", "none"));
        metadata.put("introspection_endpoint_auth_methods_supported",
                List.of("client_secret_basic", "client_secret_post"));
        metadata.put("code_challenge_methods_supported", List.of("S256"));
        // RFC 9207: every answer from /authorize carries iss, so an app can tell which server answered.
        metadata.put("authorization_response_iss_parameter_supported", true);
        metadata.put("claims_supported", CLAIMS_SUPPORTED);
        // OIDC: prompt and max_age are read at /authorize. Request objects and the claims parameter are not: these
        // say so, because Discovery reads a missing request_uri_parameter_supported as true.
        metadata.put("prompt_values_supported", List.of("none", "login", "consent", "select_account"));
        metadata.put("request_parameter_supported", false);
        metadata.put("request_uri_parameter_supported", false);
        metadata.put("claims_parameter_supported", false);
        // OpenID CIBA, poll mode only: the agent polls /token; the user approves on the /approve page.
        metadata.put("backchannel_authentication_endpoint", issuer + "/bc-authorize");
        metadata.put("backchannel_token_delivery_modes_supported", List.of("poll"));
        metadata.put("backchannel_user_code_parameter_supported", false);
        // RFC 9396: an agent may name the one payment it asks approval for (authorization_details at /bc-authorize).
        metadata.put("authorization_details_types_supported", List.of("payment"));
        return Collections.unmodifiableMap(metadata);
    }
}
