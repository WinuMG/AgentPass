package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.oauth.AuthorizeValidation.Reason;
import lk.agentpass.oauth.AuthorizeValidation.RedirectError;
import lk.agentpass.oauth.AuthorizeValidation.ShowError;
import lk.agentpass.oauth.AuthorizeValidation.Valid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * Every rule of the {@code /authorize} check (Day 4, rules a–f), in order.
 */
class AuthorizeRequestValidatorTest {

    static final String CALLBACK = "http://localhost:3000/callback";
    /** RFC 7636, Appendix B. */
    static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

    private final ClientRepository clients = mock(ClientRepository.class);
    private final AgentAccess agents = mock(AgentAccess.class);
    private final AuthorizeRequestValidator validator = new AuthorizeRequestValidator(clients, agents,
            new ResourceServers(List.of(new ResourceServers.Api("https://mcp.medibot.local", "MediBot tools",
                    List.of("doctors:read", "appointments:book"), null, List.of()))));

    @BeforeEach
    void registerTestApp() {
        when(clients.findById(anyString())).thenReturn(Optional.empty());
        when(clients.findById("test-app")).thenReturn(Optional.of(Client.confidential(
                "test-app", "Test App", ClientSecrets.hash("test-secret"),
                List.of(CALLBACK),
                List.of("openid", "profile", "email", "doctors:read"),
                List.of("authorization_code", "refresh_token"))));
    }

    @Test
    void validRequestPasses() {
        AuthorizeValidation result = validator.validate(validParams());

        assertThat(result).isInstanceOfSatisfying(Valid.class, valid -> {
            AuthorizationRequest request = valid.request();
            assertThat(request.clientId()).isEqualTo("test-app");
            assertThat(request.redirectUri()).isEqualTo(CALLBACK);
            assertThat(request.scopes()).containsExactly("openid", "email");
            assertThat(request.state()).isEqualTo("xyz");
            assertThat(request.codeChallenge()).isEqualTo(CHALLENGE);
            assertThat(request.nonce()).isEqualTo("n-1");
        });
    }

    // a) client_id

    @Test
    void unknownClientShowsTheErrorPage() {
        MultiValueMap<String, String> params = validParams();
        params.set("client_id", "no-such-app");

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.UNKNOWN_CLIENT));
    }

    @Test
    void missingClientShowsTheErrorPage() {
        MultiValueMap<String, String> params = validParams();
        params.remove("client_id");

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.UNKNOWN_CLIENT));
    }

    @Test
    void repeatedClientIdShowsTheErrorPage() {
        MultiValueMap<String, String> params = validParams();
        params.add("client_id", "test-app");

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.UNKNOWN_CLIENT));
    }

    @Test
    void unknownClientIsCheckedBeforeTheRedirectUri() {
        MultiValueMap<String, String> params = validParams();
        params.set("client_id", "no-such-app");
        params.set("redirect_uri", "https://evil.example/steal");

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.UNKNOWN_CLIENT));
    }

    // b) redirect_uri: exact match only

    @ParameterizedTest
    @ValueSource(strings = {
        "http://localhost:3000/callback/evil",
        "http://localhost:3000/callback/",
        "HTTP://localhost:3000/callback",
        "http://LOCALHOST:3000/callback",
        "http://localhost:3000/callbacK",
        "http://localhost:3000/callback?x=1",
        "http://localhost:3000/callback#x",
        "http://localhost:3000/callback%2F..",
        "http://localhost:3000/callback ",
        "http://localhost:3001/callback",
        "https://localhost:3000/callback",
        "http://localhost:3000@evil.example/callback",
        "https://evil.example/callback",
        ""
    })
    void anyOtherRedirectUriShowsTheErrorPage(String redirectUri) {
        MultiValueMap<String, String> params = validParams();
        params.set("redirect_uri", redirectUri);

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.INVALID_REDIRECT_URI));
    }

    @Test
    void missingRedirectUriShowsTheErrorPage() {
        MultiValueMap<String, String> params = validParams();
        params.remove("redirect_uri");

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.INVALID_REDIRECT_URI));
    }

    @Test
    void repeatedRedirectUriShowsTheErrorPage() {
        MultiValueMap<String, String> params = validParams();
        params.add("redirect_uri", "https://evil.example/steal");

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.INVALID_REDIRECT_URI));
    }

    @Test
    void badRedirectUriIsCheckedBeforeEverythingElse() {
        MultiValueMap<String, String> params = validParams();
        params.set("redirect_uri", "https://evil.example/steal");
        params.set("response_type", "token");
        params.remove("code_challenge");

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.INVALID_REDIRECT_URI));
    }

    // c) response_type

    @ParameterizedTest
    @ValueSource(strings = {"token", "code token", "CODE", ""})
    void otherResponseTypeIsRedirectedBack(String responseType) {
        MultiValueMap<String, String> params = validParams();
        params.set("response_type", responseType);

        assertThat(validator.validate(params)).isEqualTo(
                new RedirectError(CALLBACK, "unsupported_response_type", "response_type must be code", "xyz"));
    }

    @Test
    void missingResponseTypeIsAnInvalidRequest() {
        // A required parameter is missing (RFC 6749, Section 4.1.2.1): not an unsupported value.
        MultiValueMap<String, String> params = validParams();
        params.remove("response_type");

        assertInvalidRequest(params);
    }

    @Test
    void clientWithoutTheCodeGrantIsRefused() {
        when(clients.findById("machine-app")).thenReturn(Optional.of(Client.confidential(
                "machine-app", "Machine", ClientSecrets.hash("s"), List.of(CALLBACK), List.of("openid"),
                List.of("client_credentials"))));
        MultiValueMap<String, String> params = validParams();
        params.set("client_id", "machine-app");
        params.set("scope", "openid");

        assertThat(validator.validate(params))
                .isInstanceOfSatisfying(RedirectError.class,
                        error -> assertThat(error.error()).isEqualTo("unauthorized_client"));
    }

    // d) PKCE

    @Test
    void missingCodeChallengeIsInvalid() {
        MultiValueMap<String, String> params = validParams();
        params.remove("code_challenge");

        assertInvalidRequest(params);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "too-short",
        "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw+cM",
        "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM="
    })
    void malformedCodeChallengeIsInvalid(String challenge) {
        MultiValueMap<String, String> params = validParams();
        params.set("code_challenge", challenge);

        assertInvalidRequest(params);
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "s256", ""})
    void methodOtherThanS256IsInvalid(String method) {
        MultiValueMap<String, String> params = validParams();
        params.set("code_challenge_method", method);

        assertInvalidRequest(params);
    }

    @Test
    void missingMethodIsInvalidBecauseItMeansPlain() {
        MultiValueMap<String, String> params = validParams();
        params.remove("code_challenge_method");

        assertInvalidRequest(params);
    }

    // d) PKCE for an app with "Require PKCE" off (OAuth 2.1, Section 7.5.1)

    @Test
    void appWithoutRequirePkcePassesWithOpenidAndANonce() {
        registerApp(noPkceApp());
        MultiValueMap<String, String> params = withoutPkce(validParams("no-pkce-app"));

        assertThat(validator.validate(params)).isInstanceOfSatisfying(Valid.class, valid -> {
            assertThat(valid.request().codeChallenge()).isNull();
            assertThat(valid.request().nonce()).isEqualTo("n-1");
        });
    }

    @Test
    void appWithoutRequirePkceStillNeedsANonce() {
        registerApp(noPkceApp());
        MultiValueMap<String, String> params = withoutPkce(validParams("no-pkce-app"));
        params.remove("nonce");

        assertInvalidRequest(params);
    }

    @Test
    void appWithoutRequirePkceRefusesAnEmptyNonce() {
        registerApp(noPkceApp());
        MultiValueMap<String, String> params = withoutPkce(validParams("no-pkce-app"));
        params.set("nonce", "");

        assertInvalidRequest(params);
    }

    @Test
    void appWithoutRequirePkceStillNeedsTheOpenidScope() {
        registerApp(noPkceApp());
        MultiValueMap<String, String> params = withoutPkce(validParams("no-pkce-app"));
        params.set("scope", "email");

        assertInvalidRequest(params);
    }

    @Test
    void aChallengeThatIsSentIsCheckedEvenWhenPkceIsOptional() {
        registerApp(noPkceApp());
        MultiValueMap<String, String> plain = validParams("no-pkce-app");
        plain.set("code_challenge_method", "plain");
        MultiValueMap<String, String> malformed = validParams("no-pkce-app");
        malformed.set("code_challenge", "too-short");
        MultiValueMap<String, String> methodOnly = withoutPkce(validParams("no-pkce-app"));
        methodOnly.add("code_challenge_method", "S256");

        assertInvalidRequest(plain);
        assertInvalidRequest(malformed);
        assertInvalidRequest(methodOnly);
        assertThat(validator.validate(validParams("no-pkce-app"))).isInstanceOfSatisfying(Valid.class,
                valid -> assertThat(valid.request().codeChallenge()).isEqualTo(CHALLENGE));
    }

    @Test
    void aPublicAppAlwaysNeedsPkceEvenIfTheFlagWereOff() {
        // The entity and the V7 database check both forbid this state; the validator must not rely on them.
        Client spa = Client.publicClient("spa", "SPA", List.of(CALLBACK), List.of("openid", "email"),
                List.of("authorization_code"));
        ReflectionTestUtils.setField(spa, "requirePkce", false);
        registerApp(spa);

        assertInvalidRequest(withoutPkce(validParams("spa")));
    }

    // e) scope

    @Test
    void scopeNotAllowedForTheAppIsRefused() {
        MultiValueMap<String, String> params = validParams();
        params.set("scope", "openid appointments:book");

        assertThat(validator.validate(params)).isEqualTo(
                new RedirectError(CALLBACK, "invalid_scope", "The requested scope is not allowed", "xyz"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void emptyScopeIsRefused(String scope) {
        MultiValueMap<String, String> params = validParams();
        params.set("scope", scope);

        assertThat(validator.validate(params))
                .isInstanceOfSatisfying(RedirectError.class,
                        error -> assertThat(error.error()).isEqualTo("invalid_scope"));
    }

    @Test
    void repeatedScopeNamesAreCountedOnce() {
        MultiValueMap<String, String> params = validParams();
        params.set("scope", "email openid email");

        assertThat(validator.validate(params)).isInstanceOfSatisfying(Valid.class,
                valid -> assertThat(valid.request().scopes()).containsExactly("email", "openid"));
    }

    // f) state

    @Test
    void stateComesBackUnchangedOnEveryError() {
        String state = "a b&c={x}%20ü";
        MultiValueMap<String, String> params = validParams();
        params.set("state", state);
        params.set("response_type", "token");

        assertThat(validator.validate(params))
                .isInstanceOfSatisfying(RedirectError.class, error -> assertThat(error.state()).isEqualTo(state));
    }

    @Test
    void noStateIsSentBackWhenTheAppSentNone() {
        MultiValueMap<String, String> params = validParams();
        params.remove("state");
        params.set("scope", "admin");

        assertThat(validator.validate(params))
                .isInstanceOfSatisfying(RedirectError.class, error -> assertThat(error.state()).isNull());
    }

    @ParameterizedTest
    @ValueSource(strings = {"response_type", "scope", "state", "code_challenge", "code_challenge_method", "nonce"})
    void repeatedParameterIsInvalid(String name) {
        MultiValueMap<String, String> params = validParams();
        params.add(name, "second");

        assertInvalidRequest(params);
    }

    @Test
    void stateAndNonceUpToTheLimitPass() {
        MultiValueMap<String, String> params = validParams();
        params.set("state", "s".repeat(AuthorizeRequestValidator.MAX_STATE_OR_NONCE_LENGTH));
        params.set("nonce", "n".repeat(AuthorizeRequestValidator.MAX_STATE_OR_NONCE_LENGTH));

        assertThat(validator.validate(params)).isInstanceOf(Valid.class);
    }

    @Test
    void tooLongNonceIsInvalid() {
        MultiValueMap<String, String> params = validParams();
        params.set("nonce", "n".repeat(AuthorizeRequestValidator.MAX_STATE_OR_NONCE_LENGTH + 1));

        assertInvalidRequest(params);
    }

    @Test
    void tooLongStateIsInvalidAndNotEchoedBack() {
        MultiValueMap<String, String> params = validParams();
        params.set("state", "s".repeat(AuthorizeRequestValidator.MAX_STATE_OR_NONCE_LENGTH + 1));

        assertThat(validator.validate(params)).isInstanceOfSatisfying(RedirectError.class, error -> {
            assertThat(error.error()).isEqualTo("invalid_request");
            assertThat(error.state()).isNull();
        });
    }

    // g) OpenID Connect request parameters (Day 50)

    @Test
    void noPromptAndNoMaxAgeByDefault() {
        assertThat(validator.validate(validParams())).isInstanceOfSatisfying(Valid.class, valid -> {
            assertThat(valid.request().prompt()).isEmpty();
            assertThat(valid.request().maxAge()).isNull();
        });
    }

    @Test
    void promptValuesAreRead() {
        MultiValueMap<String, String> params = validParams();
        params.set("prompt", "login  consent");

        assertThat(validator.validate(params)).isInstanceOfSatisfying(Valid.class,
                valid -> assertThat(valid.request().prompt()).containsExactlyInAnyOrder("login", "consent"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "login", "consent", "select_account"})
    void eachPromptValueIsAccepted(String prompt) {
        MultiValueMap<String, String> params = validParams();
        params.set("prompt", prompt);

        assertThat(validator.validate(params)).isInstanceOfSatisfying(Valid.class,
                valid -> assertThat(valid.request().prompt()).containsExactly(prompt));
    }

    @ParameterizedTest
    @ValueSource(strings = {"none login", "none consent", "fresh", "LOGIN"})
    void anUnknownPromptOrNoneWithAnotherValueIsInvalid(String prompt) {
        // OIDC Core 3.1.2.1: "none" must not be combined with any other value.
        MultiValueMap<String, String> params = validParams();
        params.set("prompt", prompt);

        assertInvalidRequest(params);
    }

    @ParameterizedTest
    @ValueSource(strings = {"prompt", "max_age"})
    void repeatedOidcParameterIsInvalid(String name) {
        MultiValueMap<String, String> params = validParams();
        params.add(name, "login");
        params.add(name, "60");

        assertInvalidRequest(params);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "1", "3600"})
    void maxAgeIsRead(String maxAge) {
        MultiValueMap<String, String> params = validParams();
        params.set("max_age", maxAge);

        assertThat(validator.validate(params)).isInstanceOfSatisfying(Valid.class,
                valid -> assertThat(valid.request().maxAge()).isEqualTo(Long.parseLong(maxAge)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "abc", "", "1.5", "99999999999999999999"})
    void aMaxAgeThatIsNotANonNegativeWholeNumberIsInvalid(String maxAge) {
        MultiValueMap<String, String> params = validParams();
        params.set("max_age", maxAge);

        assertInvalidRequest(params);
    }

    @Test
    void aRequestObjectIsNotSupported() {
        MultiValueMap<String, String> params = validParams();
        params.set("request", "eyJhbGciOiJub25lIn0.e30.");

        assertThat(validator.validate(params)).isEqualTo(new RedirectError(CALLBACK, "request_not_supported",
                "Request objects are not supported: send the parameters themselves", "xyz"));
    }

    @Test
    void aRequestUriIsNotSupported() {
        MultiValueMap<String, String> params = validParams();
        params.set("request_uri", "https://app.example/request.jwt");

        assertThat(validator.validate(params)).isEqualTo(new RedirectError(CALLBACK, "request_uri_not_supported",
                "request_uri is not supported: send the parameters themselves", "xyz"));
    }

    @Test
    void aRequestObjectFromAnUntrustedReturnAddressStillShowsTheErrorPage() {
        MultiValueMap<String, String> params = validParams();
        params.set("request", "x");
        params.set("redirect_uri", "https://evil.example/steal");

        assertThat(validator.validate(params)).isEqualTo(new ShowError(Reason.INVALID_REDIRECT_URI));
    }

    private void assertInvalidRequest(MultiValueMap<String, String> params) {
        assertThat(validator.validate(params)).isInstanceOfSatisfying(RedirectError.class, error -> {
            assertThat(error.redirectUri()).isEqualTo(CALLBACK);
            assertThat(error.error()).isEqualTo("invalid_request");
            assertThat(error.state()).isEqualTo("xyz");
        });
    }

    private void registerApp(Client client) {
        when(clients.findById(client.getId())).thenReturn(Optional.of(client));
    }

    private static Client noPkceApp() {
        Client client = Client.confidential("no-pkce-app", "No PKCE", ClientSecrets.hash("s"), List.of(CALLBACK),
                List.of("openid", "email"), List.of("authorization_code"));
        client.changeRequirePkce(false);
        return client;
    }

    private static MultiValueMap<String, String> withoutPkce(MultiValueMap<String, String> params) {
        params.remove("code_challenge");
        params.remove("code_challenge_method");
        return params;
    }

    static MultiValueMap<String, String> validParams() {
        return validParams("test-app");
    }

    static MultiValueMap<String, String> validParams(String clientId) {
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add("response_type", "code");
        params.add("client_id", clientId);
        params.add("redirect_uri", CALLBACK);
        params.add("scope", "openid email");
        params.add("state", "xyz");
        params.add("code_challenge", CHALLENGE);
        params.add("code_challenge_method", "S256");
        params.add("nonce", "n-1");
        return params;
    }
}
