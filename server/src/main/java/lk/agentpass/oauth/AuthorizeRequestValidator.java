package lk.agentpass.oauth;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.config.ResourceServers.Api;
import lk.agentpass.consents.AgentConsentService;
import lk.agentpass.oauth.AuthorizeValidation.Reason;
import lk.agentpass.oauth.AuthorizeValidation.RedirectError;
import lk.agentpass.oauth.AuthorizeValidation.ShowError;
import lk.agentpass.oauth.AuthorizeValidation.Valid;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;

/**
 * Checks a {@code /authorize} request (FR-02) before anything is shown to the user.
 *
 * <p>The order is a security rule: the app ({@code client_id}) and its return address ({@code redirect_uri}) are
 * checked first, and until both are trusted no error is ever sent to the return address. Otherwise anyone could use
 * AgentPass to send people to a site of their choice (open redirect) or receive their login.
 */
@Component
public class AuthorizeRequestValidator {

    static final String AUTHORIZATION_CODE = GrantTypes.AUTHORIZATION_CODE;

    /** RFC 7636, Section 4.2: BASE64URL(SHA-256(verifier)) is 43 characters; up to 128 are allowed. */
    private static final Pattern CODE_CHALLENGE = Pattern.compile("[A-Za-z0-9._~-]{43,128}");

    private static final int MAX_CLIENT_ID_LENGTH = 100;

    static final int MAX_STATE_OR_NONCE_LENGTH = 512;

    private static final List<String> SINGLE_VALUE_PARAMETERS = List.of(
            "response_type", "scope", "state", "code_challenge", "code_challenge_method", "nonce", "resource",
            "prompt", "max_age");

    /** OIDC Core 3.1.2.1. {@code select_account} is accepted: a session has one account, so there is no choice. */
    private static final Set<String> PROMPT_VALUES = Set.of(AuthorizationRequest.PROMPT_NONE,
            AuthorizationRequest.PROMPT_LOGIN, AuthorizationRequest.PROMPT_CONSENT,
            AuthorizationRequest.PROMPT_SELECT_ACCOUNT);

    private static final Pattern WHOLE_NUMBER = Pattern.compile("[0-9]{1,10}");

    private final ClientRepository clients;
    private final AgentAccess agents;
    private final ResourceServers resources;

    public AuthorizeRequestValidator(ClientRepository clients, AgentAccess agents, ResourceServers resources) {
        this.clients = clients;
        this.agents = agents;
        this.resources = resources;
    }

    /** Checks the query parameters of one {@code /authorize} request. */
    public AuthorizeValidation validate(MultiValueMap<String, String> params) {
        // a) the app must be registered
        Optional<String> clientId = single(params, "client_id");
        Optional<Client> client = clientId
                .filter(id -> !id.isBlank() && id.length() <= MAX_CLIENT_ID_LENGTH)
                .flatMap(clients::findById);
        if (client.isEmpty()) {
            return new ShowError(Reason.UNKNOWN_CLIENT);
        }

        // b) exact, letter-by-letter match with a registered return address: no prefix or normalised match (only the
        //    port of a loopback IP may differ, OAuth 2.1 Section 8.4.2: see RedirectUris)
        Optional<String> redirectUri = single(params, "redirect_uri");
        if (redirectUri.isEmpty() || !RedirectUris.matches(client.get().getRedirectUris(), redirectUri.get())) {
            return new ShowError(Reason.INVALID_REDIRECT_URI);
        }

        // From here on the return address is trusted, so errors go back to the app, always with its state (f).
        String uri = redirectUri.get();
        String state = params.getFirst("state");
        for (String name : SINGLE_VALUE_PARAMETERS) {
            if (count(params, name) > 1) {
                return new RedirectError(uri, "invalid_request", name + " must not be repeated", state);
            }
        }
        // Both end up in the session and in Redis. An oversized state is not echoed back.
        if (state != null && state.length() > MAX_STATE_OR_NONCE_LENGTH) {
            return new RedirectError(uri, "invalid_request", "state is too long", null);
        }
        String nonce = params.getFirst("nonce");
        if (nonce != null && nonce.length() > MAX_STATE_OR_NONCE_LENGTH) {
            return new RedirectError(uri, "invalid_request", "nonce is too long", state);
        }

        // OIDC Core 6: a request object (by value or by reference) is not supported, and its contents must not be
        // silently ignored either: the app would believe its signed parameters were used.
        if (params.containsKey("request")) {
            return new RedirectError(uri, "request_not_supported",
                    "Request objects are not supported: send the parameters themselves", state);
        }
        if (params.containsKey("request_uri")) {
            return new RedirectError(uri, "request_uri_not_supported",
                    "request_uri is not supported: send the parameters themselves", state);
        }

        // c) only the authorization code flow exists in OAuth 2.1
        if (!params.containsKey("response_type")) {
            return new RedirectError(uri, "invalid_request", "response_type is missing", state);
        }
        if (!"code".equals(params.getFirst("response_type"))) {
            return new RedirectError(uri, "unsupported_response_type", "response_type must be code", state);
        }
        if (!client.get().getGrantTypes().contains(AUTHORIZATION_CODE)) {
            return new RedirectError(uri, "unauthorized_client",
                    "This client may not use the authorization code flow", state);
        }
        // An AI agent that is suspended, revoked, expired, or whose owner is disabled may not ask anyone for anything.
        Optional<Agent> agent = agents.agentOf(client.get().getId());
        if (agent.isPresent() && !agents.mayAct(agent.get())) {
            return new RedirectError(uri, "unauthorized_client", "This agent may not act now", state);
        }

        // d) PKCE, only S256 ("plain" would send the secret itself). A challenge that is sent is always checked,
        // and the token endpoint will want its verifier. Without one, only an app with "Require PKCE" off goes on.
        String codeChallenge = params.getFirst("code_challenge");
        boolean pkceSent = codeChallenge != null || params.getFirst("code_challenge_method") != null;
        // A public app always needs PKCE; the V7 database check says the same, this does not rely on it.
        if (pkceSent || client.get().requiresPkce() || !client.get().isConfidential()) {
            if (codeChallenge == null || !CODE_CHALLENGE.matcher(codeChallenge).matches()) {
                return new RedirectError(uri, "invalid_request", "code_challenge is missing or malformed", state);
            }
            if (!"S256".equals(params.getFirst("code_challenge_method"))) {
                return new RedirectError(uri, "invalid_request", "code_challenge_method must be S256", state);
            }
        }

        // e) every requested scope must be allowed for this app
        Set<String> scopes = parseScopes(params.getFirst("scope"));
        if (scopes.isEmpty() || !client.get().getAllowedScopes().containsAll(scopes)) {
            return new RedirectError(uri, "invalid_scope", "The requested scope is not allowed", state);
        }
        // An agent's risky scopes are never given in advance: the user approves each such action on its own (CIBA).
        // They are left out of what is asked; the token's "scope" shows what was really granted.
        if (agent.isPresent()) {
            List<String> offered = AgentConsentService.offer(agent.get(), scopes);
            if (offered.isEmpty()) {
                return new RedirectError(uri, "invalid_scope",
                        "These actions are approved one at a time and cannot be allowed in advance", state);
            }
            scopes.retainAll(offered);
        }

        // f) the API the token is for (RFC 8707): one of agentpass.resources, and only scopes it accepts. An AI
        //    agent never gets one here: a token for the API from the user's own login would let it act with no "act"
        //    claim, skipping delegation. Agents get API tokens through Token Exchange (or CIBA) only.
        String resource = null;
        String askedResource = params.getFirst("resource");
        if (askedResource != null) {
            if (agent.isPresent()) {
                return new RedirectError(uri, "invalid_target",
                        "AI agents get tokens for an API through Token Exchange", state);
            }
            Optional<Api> api = resources.find(askedResource);
            if (api.isEmpty()) {
                return new RedirectError(uri, "invalid_target", "Unknown resource", state);
            }
            if (ApiScopes.limit(api.get(), scopes) instanceof ApiScopes.Result.Refused refused) {
                return new RedirectError(uri, refused.error(), refused.description(), state);
            }
            resource = api.get().uri();
        }

        // Without PKCE the OIDC nonce must bind the code to this login instead (OAuth 2.1, Section 7.5.1), and only
        // a confidential app (it proves who it is at /token) may get here.
        if (!pkceSent && (!scopes.contains(ScopeDescriptions.OPENID) || nonce == null || nonce.isEmpty())) {
            return new RedirectError(uri, "invalid_request",
                    "Without PKCE, the openid scope and a nonce are required", state);
        }

        // g) OIDC: how fresh the login must be, and which pages the app wants shown or not
        Set<String> prompt = parsePrompt(params.getFirst("prompt"));
        if (prompt == null) {
            return new RedirectError(uri, "invalid_request",
                    "prompt must be none, or any of login, consent and select_account", state);
        }
        String maxAgeText = params.getFirst("max_age");
        Long maxAge = null;
        if (maxAgeText != null) {
            if (!WHOLE_NUMBER.matcher(maxAgeText).matches()) {
                return new RedirectError(uri, "invalid_request", "max_age must be a whole number of seconds", state);
            }
            maxAge = Long.parseLong(maxAgeText);
        }

        return new Valid(new AuthorizationRequest(client.get().getId(), uri, List.copyOf(scopes), state,
                codeChallenge, nonce, resource, prompt, maxAge));
    }

    /** The prompt values, or {@code null} when one is unknown or {@code none} comes with another value. */
    private static Set<String> parsePrompt(String prompt) {
        Set<String> values = parseScopes(prompt);
        if (!PROMPT_VALUES.containsAll(values)
                || values.contains(AuthorizationRequest.PROMPT_NONE) && values.size() > 1) {
            return null;
        }
        return values;
    }

    /** The value of a parameter given exactly once; a missing or repeated parameter gives empty. */
    private static Optional<String> single(MultiValueMap<String, String> params, String name) {
        return count(params, name) == 1 ? Optional.ofNullable(params.getFirst(name)) : Optional.empty();
    }

    private static int count(MultiValueMap<String, String> params, String name) {
        List<String> values = params.get(name);
        return values == null ? 0 : values.size();
    }

    private static Set<String> parseScopes(String scope) {
        Set<String> scopes = new LinkedHashSet<>();
        if (scope != null) {
            for (String part : scope.split(" ")) {
                if (!part.isEmpty()) {
                    scopes.add(part);
                }
            }
        }
        return scopes;
    }
}
