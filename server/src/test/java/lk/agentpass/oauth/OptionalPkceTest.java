package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * A confidential app with "Require PKCE" off (Day 22): {@code /authorize} without a challenge, but with
 * {@code openid} and a nonce, and {@code /token} without a verifier. Every way around it is refused.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class OptionalPkceTest {

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String SECRET = "no-pkce-secret";
    private static final List<String> SCOPES = List.of("openid", "email");
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private AppConsentStore consents;

    @Autowired
    private SignupService signupService;

    @Autowired
    private JdbcTemplate jdbc;

    private MockHttpSession session;
    private User user;
    private String app;

    @BeforeEach
    void setUp() {
        user = signupService.signup("pkce-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        app = "no-pkce-" + UUID.randomUUID();
        Client client = Client.confidential(app, "No PKCE", ClientSecrets.hash(SECRET), List.of(CALLBACK), SCOPES,
                List.of(GrantTypes.AUTHORIZATION_CODE));
        client.changeRequirePkce(false);
        clients.save(client);
        consents.grant(user.getId(), app, SCOPES);
    }

    @Test
    void openidAndANonceWorkWithoutPkce() throws Exception {
        String code = code(authorize(SCOPES, "nonce-1", null));

        String body = mvc.perform(exchange(code, null)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        SignedJWT idToken = SignedJWT.parse(JsonPath.read(body, "$.id_token"));
        assertThat(idToken.getJWTClaimsSet().getStringClaim("nonce")).isEqualTo("nonce-1");
    }

    @Test
    void withoutPkceANonceIsRequired() throws Exception {
        assertError(authorize(SCOPES, null, null), "invalid_request");
    }

    @Test
    void withoutPkceTheOpenidScopeIsRequired() throws Exception {
        assertError(authorize(List.of("email"), "nonce-1", null), "invalid_request");
    }

    @Test
    void anAppWithRequirePkceOnStillNeedsItEvenWithANonce() throws Exception {
        Client client = clients.findById(app).orElseThrow();
        client.changeRequirePkce(true);
        clients.save(client);

        assertError(authorize(SCOPES, "nonce-1", null), "invalid_request");
    }

    @Test
    void aChallengeThatWasSentMustBeProvedEvenWhenPkceIsOff() throws Exception {
        String verifier = newVerifier();

        String missing = code(authorize(SCOPES, "nonce-1", challenge(verifier)));
        refused(mvc.perform(exchange(missing, null)));

        String wrong = code(authorize(SCOPES, "nonce-1", challenge(verifier)));
        refused(mvc.perform(exchange(wrong, newVerifier())));

        String right = code(authorize(SCOPES, "nonce-1", challenge(verifier)));
        mvc.perform(exchange(right, verifier)).andExpect(status().isOk());
    }

    @Test
    void aVerifierForACodeWithoutAChallengeIsADowngradeAndRefused() throws Exception {
        String code = code(authorize(SCOPES, "nonce-1", null));

        refused(mvc.perform(exchange(code, newVerifier())));
        refused(mvc.perform(exchange(code, null))); // and the code is used up
    }

    @Test
    void turningRequirePkceBackOnStopsCodesIssuedWithoutIt() throws Exception {
        String code = code(authorize(SCOPES, "nonce-1", null));
        Client client = clients.findById(app).orElseThrow();
        client.changeRequirePkce(true);
        clients.save(client);

        refused(mvc.perform(exchange(code, null)));
    }

    @Test
    void theDatabaseRefusesAPublicAppWithoutPkce() {
        String spa = "spa-" + UUID.randomUUID();
        clients.save(Client.publicClient(spa, "SPA", List.of(CALLBACK), SCOPES,
                List.of(GrantTypes.AUTHORIZATION_CODE)));

        assertThatThrownBy(() -> jdbc.update("update clients set require_pkce = false where id = ?", spa))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // Helpers

    private ResultActions authorize(List<String> scopes, String nonce, String challenge) throws Exception {
        MockHttpServletRequestBuilder request = get("/authorize").session(session)
                .queryParam("response_type", "code")
                .queryParam("client_id", app)
                .queryParam("redirect_uri", CALLBACK)
                .queryParam("scope", String.join(" ", scopes))
                .queryParam("state", "xyz");
        if (nonce != null) {
            request.queryParam("nonce", nonce);
        }
        if (challenge != null) {
            request.queryParam("code_challenge", challenge).queryParam("code_challenge_method", "S256");
        }
        return mvc.perform(request).andExpect(status().isFound());
    }

    private static String code(ResultActions authorize) {
        String code = redirect(authorize).getQueryParams().getFirst("code");
        assertThat(code).isNotBlank();
        return code;
    }

    private static void assertError(ResultActions authorize, String error) {
        UriComponents location = redirect(authorize);
        assertThat(location.getQueryParams().getFirst("error")).isEqualTo(error);
        assertThat(location.getQueryParams().getFirst("code")).isNull();
    }

    private static UriComponents redirect(ResultActions authorize) {
        String location = authorize.andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).startsWith(CALLBACK + "?");
        return UriComponentsBuilder.fromUriString(location).build();
    }

    private MockHttpServletRequestBuilder exchange(String code, String verifier) {
        MockHttpServletRequestBuilder request = post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .with(httpBasic(app, SECRET));
        if (verifier != null) {
            request.formField("code_verifier", verifier);
        }
        return request;
    }

    private static void refused(ResultActions result) throws Exception {
        result.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"))
                .andExpect(jsonPath("$.access_token").doesNotExist());
    }

    private static String newVerifier() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }
}
