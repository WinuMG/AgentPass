package lk.agentpass.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.util.Optional;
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
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /authorize}: where an app sends the user to log in (FR-02, authorization code flow with PKCE).
 *
 * <ol>
 *   <li>Check the request; an untrusted app or return address gets our error page, other errors go to the app.</li>
 *   <li>Not logged in: remember the request and go to {@code /login}, which comes back here.</li>
 *   <li>Scopes allowed before: issue the code at once. Otherwise ask on {@code /consent}.</li>
 * </ol>
 * For an AI agent's client "allowed before" means a consent in force (table {@code consents}, with an end date);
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

    public AuthorizeController(AuthorizeRequestValidator validator, UserRepository users, AppConsentStore consents,
            AuthorizationCodeStore codes, AuthorizeRedirects redirects, AgentAccess agents,
            AgentConsentService agentConsents) {
        this.validator = validator;
        this.users = users;
        this.consents = consents;
        this.codes = codes;
        this.redirects = redirects;
        this.agents = agents;
        this.agentConsents = agentConsents;
    }

    @GetMapping("/authorize")
    ResponseEntity<Void> authorize(@RequestParam MultiValueMap<String, String> params, HttpServletRequest request) {
        return switch (validator.validate(params)) {
            case ShowError error -> redirect(ERROR_PAGE + "?reason=" + error.reason().name());
            case RedirectError error -> redirect(
                    redirects.error(error.redirectUri(), error.error(), error.description(), error.state()));
            case Valid valid -> continueValid(valid.request(), request);
        };
    }

    private ResponseEntity<Void> continueValid(AuthorizationRequest authorization, HttpServletRequest request) {
        Optional<SignedInUser> user = SignedInUser.from(request.getSession(false))
                .filter(signedIn -> users.existsByIdAndDisabledFalse(signedIn.userId()));
        if (user.isEmpty()) {
            // Only this server writes CONTINUE, and only with our own /authorize path.
            request.getSession(true).setAttribute(SessionKeys.CONTINUE, "/authorize?" + request.getQueryString());
            return redirect(LOGIN_PAGE);
        }

        SignedInUser signedIn = user.get();
        Optional<Agent> agent = agents.agentOf(authorization.clientId());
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
            String code = codes.issue(AuthorizationCode.of(authorization, signedIn.userId(), signedIn.authTime()));
            return redirect(redirects.code(authorization, code));
        }

        HttpSession session = request.getSession(true);
        session.setAttribute(SessionKeys.PENDING_AUTHORIZATION,
                new PendingAuthorization(UUID.randomUUID().toString(), authorization));
        return redirect(CONSENT_PAGE);
    }

    private static ResponseEntity<Void> redirect(String location) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(location)).build();
    }
}
