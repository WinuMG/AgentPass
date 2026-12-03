package lk.agentpass.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.UUID;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.consents.AgentConsentService;
import lk.agentpass.consents.Consent;
import lk.agentpass.oauth.AuthorizeValidation.RedirectError;
import lk.agentpass.oauth.AuthorizeValidation.ShowError;
import lk.agentpass.oauth.AuthorizeValidation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /authorize} (and {@code POST}, OIDC Core 3.1.2.1): where an app sends the user to log in (FR-02,
 * authorization code flow with PKCE).
 *
 * <ol>
 *   <li>Check the request; an untrusted app or return address gets our error page, other errors go to the app.</li>
 *   <li>Not logged in, or the app wants a newer login ({@code prompt=login}, {@code max_age}): remember the request
 *       and go to {@code /login}, which comes back here.</li>
 *   <li>Scopes allowed before (and no {@code prompt=consent}): issue the code at once. Otherwise ask on
 *       {@code /consent}.</li>
 * </ol>
 * With {@code prompt=none} no page is ever shown: where one would be, the app gets {@code login_required} or
 * {@code consent_required} instead.
 *
 * <p>For an AI agent's client "allowed before" means a consent in force (table {@code consents}, with an end date);
 * {@code app_consents} is never used for agents.
 */
@RestController
public class AuthorizeController {

    static final String ERROR_PAGE = "/oauth/error";
    static final String CONSENT_PAGE = "/consent";
    static final String LOGIN_PAGE = "/login";

    private final AuthorizeRequestValidator validator;
    private final UserRepository users;
    private final AppConsentStore consents;
    private final AuthorizationCodeStore codes;
    private final AuthorizeRedirects redirects;
    private final AgentAccess agents;
    private final AgentConsentService agentConsents;
    private final Clock clock;

    public AuthorizeController(AuthorizeRequestValidator validator, UserRepository users, AppConsentStore consents,
            AuthorizationCodeStore codes, AuthorizeRedirects redirects, AgentAccess agents,
            AgentConsentService agentConsents, Clock clock) {
        this.validator = validator;
        this.users = users;
        this.consents = consents;
        this.codes = codes;
        this.redirects = redirects;
        this.agents = agents;
        this.agentConsents = agentConsents;
        this.clock = clock;
    }

    @GetMapping("/authorize")
    ResponseEntity<Void> authorize(@RequestParam MultiValueMap<String, String> params, HttpServletRequest request) {
        return handle(params, "/authorize?" + request.getQueryString(), request);
    }

    /** The same request as a form post; the saved return path after login is the equivalent GET. */
    @PostMapping(path = "/authorize", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<Void> authorizeByPost(@RequestParam MultiValueMap<String, String> params,
            HttpServletRequest request) {
        return handle(params, asGetPath(params), request);
    }

    private ResponseEntity<Void> handle(MultiValueMap<String, String> params, String continuePath,
            HttpServletRequest request) {
        return switch (validator.validate(params)) {
            case ShowError error -> redirect(ERROR_PAGE + "?reason=" + error.reason().name());
            case RedirectError error -> redirect(
                    redirects.error(error.redirectUri(), error.error(), error.description(), error.state()));
            case Valid valid -> continueValid(valid.request(), continuePath, request);
        };
    }

    private ResponseEntity<Void> continueValid(AuthorizationRequest authorization, String continuePath,
            HttpServletRequest request) {
        HttpSession existing = request.getSession(false);
        Optional<SignedInUser> user = SignedInUser.from(existing)
                .filter(signedIn -> users.existsByIdAndDisabledFalse(signedIn.userId()));
        if (user.isEmpty() || needsNewLogin(authorization, user.get(), existing)) {
            if (authorization.promptNone()) {
                return redirect(redirects.error(authorization.redirectUri(), "login_required",
                        "The user must log in", authorization.state()));
            }
            HttpSession session = request.getSession(true);
            // Only this server writes CONTINUE, and only with our own /authorize path.
            session.setAttribute(SessionKeys.CONTINUE, continuePath);
            session.setAttribute(SessionKeys.LOGIN_REQUESTED_AT, clock.instant());
            return redirect(LOGIN_PAGE);
        }
        existing.removeAttribute(SessionKeys.LOGIN_REQUESTED_AT);

        SignedInUser signedIn = user.get();
        Optional<Agent> agent = agents.agentOf(authorization.clientId());
        // prompt=consent: ask again even when the scopes were allowed before.
        if (!authorization.prompt().contains(AuthorizationRequest.PROMPT_CONSENT)) {
            if (agent.isPresent()) {
                Optional<Consent> active = agentConsents.active(signedIn.userId(), agent.get().getId())
                        .filter(consent -> consent.covers(authorization.scopes()));
                if (active.isPresent()) {
                    String code = codes.issue(AuthorizationCode.forConsent(authorization, signedIn.userId(),
                            signedIn.authTime(), active.get().getId(), active.get().getExpiresAt()));
                    return redirect(redirects.code(authorization, code));
                }
            } else if (consents.grantedScopes(signedIn.userId(), authorization.clientId())
                    .containsAll(authorization.scopes())) {
                String code = codes.issue(AuthorizationCode.of(authorization, signedIn.userId(),
                        signedIn.authTime()));
                return redirect(redirects.code(authorization, code));
            }
        }

        if (authorization.promptNone()) {
            return redirect(redirects.error(authorization.redirectUri(), "consent_required",
                    "The user has not allowed this yet", authorization.state()));
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(SessionKeys.PENDING_AUTHORIZATION,
                new PendingAuthorization(UUID.randomUUID().toString(), authorization));
        return redirect(CONSENT_PAGE);
    }

    /**
     * The app wants a login newer than this one ({@code prompt=login}, or {@code max_age} seconds have passed since
     * it), and the user has not logged in since this server last asked them to. The second part ends the request
     * that comes back after the new login: it would otherwise ask for a login again, forever.
     */
    private boolean needsNewLogin(AuthorizationRequest authorization, SignedInUser user, HttpSession session) {
        Instant now = clock.instant();
        boolean tooOld = authorization.maxAge() != null
                && user.authTime().plusSeconds(authorization.maxAge()).isBefore(now);
        if (!tooOld && !authorization.prompt().contains(AuthorizationRequest.PROMPT_LOGIN)) {
            return false;
        }
        return !(session.getAttribute(SessionKeys.LOGIN_REQUESTED_AT) instanceof Instant requestedAt
                && !user.authTime().isBefore(requestedAt));
    }

    /**
     * {@code /authorize?...} with the posted parameters, for the browser to come back to. A space is written as
     * {@code %20}, never {@code +}: not every reader of a query string turns {@code +} back into a space.
     */
    private static String asGetPath(MultiValueMap<String, String> params) {
        StringJoiner query = new StringJoiner("&", "/authorize?", "");
        params.forEach((name, values) -> values.forEach(value -> query.add(encode(name) + "=" + encode(value))));
        return query.toString();
    }

    private static String encode(String text) {
        // URLEncoder writes a real "+" as %2B, so every "+" left is a space.
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static ResponseEntity<Void> redirect(String location) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(location)).build();
    }
}
