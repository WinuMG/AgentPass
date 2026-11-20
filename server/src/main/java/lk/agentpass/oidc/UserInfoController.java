package lk.agentpass.oidc;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import lk.agentpass.oauth.AccessTokenVerifier;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.oauth.VerifiedAccessToken;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * {@code GET/POST /userinfo} (OIDC Core 5.3): the claims about the user an access token was issued for.
 *
 * <p>Bearer token rules (RFC 6750): the token comes from {@code Authorization: Bearer}, or for POST from a form
 * field {@code access_token}, never from the URL (URLs end up in logs). No cookie or session is used, so CSRF does not
 * apply. Claims follow the granted scopes: {@code sub} always, {@code email} only with the {@code email} scope.
 */
@RestController
public class UserInfoController {

    static final String REALM = "realm=\"agentpass\"";
    static final String INVALID_TOKEN = "The access token is invalid or expired";

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String ACCESS_TOKEN = "access_token";

    private final AccessTokenVerifier verifier;
    private final UserRepository users;
    private final AgentAccess agents;

    public UserInfoController(AccessTokenVerifier verifier, UserRepository users, AgentAccess agents) {
        this.verifier = verifier;
        this.users = users;
        this.agents = agents;
    }

    @RequestMapping(path = "/userinfo", method = {RequestMethod.GET, RequestMethod.POST})
    ResponseEntity<?> userInfo(HttpServletRequest request) {
        if (tokenInUrl(request)) {
            return invalidRequest("Send the access token in the Authorization header, never in the URL");
        }
        List<String> headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        String[] formTokens = "POST".equals(request.getMethod()) ? request.getParameterValues(ACCESS_TOKEN) : null;
        if (headers.size() > 1 || (formTokens != null && formTokens.length > 1)) {
            return invalidRequest("Send exactly one access token");
        }
        String headerToken = headers.isEmpty() ? null : bearerToken(headers.getFirst());
        String formToken = formTokens == null ? null : formTokens[0];
        if (headerToken != null && formToken != null) {
            return invalidRequest("Use only one way to send the access token");
        }
        String token = headerToken != null ? headerToken : formToken;
        if (token == null || token.isEmpty()) {
            // RFC 6750, Section 3.1: no credentials at all gets the challenge without an error code.
            return challenge(HttpStatus.UNAUTHORIZED, "Bearer " + REALM, null, null);
        }

        VerifiedAccessToken accessToken;
        switch (verifier.verify(token)) {
            case Rejected rejected -> {
                return invalidToken();
            }
            case Verified verified -> accessToken = verified.token();
        }
        if (!accessToken.hasScope(ScopeDescriptions.OPENID)) {
            return challenge(HttpStatus.FORBIDDEN,
                    "Bearer " + REALM + ", error=\"insufficient_scope\", scope=\"openid\"",
                    "insufficient_scope", "The access token does not have the openid scope");
        }
        // A suspended, revoked or expired agent's token is no longer valid, even before it expires.
        Optional<User> user = agents.isBlocked(accessToken.clientId()) ? Optional.empty() : userOf(accessToken);
        if (user.isEmpty()) {
            return invalidToken();
        }

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", user.get().getId().toString());
        if (accessToken.hasScope(ScopeDescriptions.EMAIL)) {
            claims.put("email", user.get().getEmail());
            claims.put("email_verified", user.get().isEmailVerified());
        }
        return noStore(ResponseEntity.ok()).body(claims);
    }

    /** The token after {@code Bearer } (any letter case), or {@code null} for other schemes. */
    private static String bearerToken(String header) {
        if (!header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        return header.substring(BEARER_PREFIX.length()).strip();
    }

    private static boolean tokenInUrl(HttpServletRequest request) {
        String query = request.getQueryString();
        return query != null
                && UriComponentsBuilder.newInstance().query(query).build().getQueryParams().containsKey(ACCESS_TOKEN);
    }

    /** The user still exists; a token for a deleted account is no longer valid. */
    private Optional<User> userOf(VerifiedAccessToken token) {
        try {
            return users.findById(UUID.fromString(token.subject())).filter(user -> !user.isDisabled());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static ResponseEntity<?> invalidToken() {
        return challenge(HttpStatus.UNAUTHORIZED,
                "Bearer " + REALM + ", error=\"invalid_token\", error_description=\"" + INVALID_TOKEN + "\"",
                "invalid_token", INVALID_TOKEN);
    }

    private static ResponseEntity<?> invalidRequest(String description) {
        return challenge(HttpStatus.BAD_REQUEST, "Bearer " + REALM + ", error=\"invalid_request\"",
                "invalid_request", description);
    }

    /** An RFC 6750 error: the challenge header, plus the same error as JSON for humans. */
    private static ResponseEntity<?> challenge(HttpStatus status, String wwwAuthenticate, String error,
            String description) {
        ResponseEntity.BodyBuilder builder = noStore(ResponseEntity.status(status))
                .header(HttpHeaders.WWW_AUTHENTICATE, wwwAuthenticate);
        if (error == null) {
            return builder.build();
        }
        return builder.body(Map.of("error", error, "error_description", description));
    }

    private static ResponseEntity.BodyBuilder noStore(ResponseEntity.BodyBuilder builder) {
        return builder
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache");
    }
}
