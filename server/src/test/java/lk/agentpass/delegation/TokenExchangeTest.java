package lk.agentpass.delegation;

import static lk.agentpass.delegation.AgentFixture.fields;
import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.oauth.AppConsentStore;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Token Exchange (FR-12, Days 26–27): MediBot swaps Kasun's token and its own for a small token that acts for
 * Kasun at one API. One test for the right answer, and one for each way it is refused.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.introspection-clients=" + TokenExchangeTest.API)
@AutoConfigureMockMvc
class TokenExchangeTest {

    static final String API = "medibot-mcp";
    static final String API_SECRET = "api-secret";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private AppConsentStore appConsents;

    @Autowired
    private JdbcTemplate jdbc;

    private AgentFixture fixture;
    private User kasun;
    private MockHttpSession session;
    private Registered medibot;
    private String subject;
    private String actor;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new AgentFixture(mvc, agentService);
        User owner = signupService.signup("owner-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = loggedIn(kasun);
        medibot = fixture.registerMediBot(owner);
        subject = fixture.subjectToken(session, medibot, "openid doctors:read appointments:book", "1d");
        actor = fixture.actorToken(medibot);
        if (!clients.existsById(API)) {
            clients.save(Client.confidential(API, "MediBot MCP", ClientSecrets.hash(API_SECRET), List.of(),
                    List.of(), List.of()));
        }
    }

    // The right answer

    @Test
    void theNewTokenActsForKasunAtOneApiWithOnlyAllowedScopes() throws Exception {
        Map<String, String> form = fields(subject, actor);
        form.put("scope", "appointments:book doctors:read");

        String body = fixture.exchange(medibot, form)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.issued_token_type").value(TokenExchangeHandler.ACCESS_TOKEN_TYPE))
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.scope").value("doctors:read appointments:book"))
                .andExpect(jsonPath("$.refresh_token").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        JWTClaimsSet claims = SignedJWT.parse(JsonPath.<String>read(body, "$.access_token")).getJWTClaimsSet();
        UUID consentId = jdbc.queryForObject("select id from consents where user_id = ? and revoked_at is null",
                UUID.class, kasun.getId());
        Instant consentEnd = jdbc.queryForObject("select expires_at from consents where id = ?",
                Timestamp.class, consentId).toInstant();
        assertThat(claims.getSubject()).isEqualTo(kasun.getId().toString());
        assertThat(claims.getJSONObjectClaim("act")).isEqualTo(Map.of("sub", medibot.agent().clientId()));
        assertThat(claims.getAudience()).containsExactly(AgentFixture.RESOURCE);
        assertThat(claims.getStringClaim("client_id")).isEqualTo(medibot.agent().clientId());
        assertThat(claims.getStringClaim("cid")).isEqualTo(consentId.toString());
        assertThat(claims.getStringClaim("scope")).isEqualTo("doctors:read appointments:book");
        assertThat(claims.getJWTID()).isNotBlank();
        long lifetime = claims.getExpirationTime().toInstant().getEpochSecond()
                - claims.getIssueTime().toInstant().getEpochSecond();
        assertThat(lifetime).as("delegated tokens live 5 minutes (Section 12.1)").isBetween(1L, 5L * 60);
        assertThat(claims.getExpirationTime().toInstant()).isBefore(consentEnd.plusSeconds(1));
        assertThat(JsonPath.<Integer>read(body, "$.expires_in")).isEqualTo((int) lifetime);

        assertThat(jdbc.queryForObject("select details::text from audit_events where event_type = 'token.exchanged'"
                + " and user_id = ? and agent_id = ?", String.class, kasun.getId(), medibot.agent().id()))
                .contains(AgentFixture.RESOURCE).contains(consentId.toString())
                .doesNotContain(JsonPath.<String>read(body, "$.access_token"));
    }

    @Test
    void withoutAScopeTheTokenGetsEverythingTheUserAndTheAdminAllowThatTheApiAccepts() throws Exception {
        // openid is about the login: it never goes into a token for an API (RFC 8707, Day 38).
        fixture.exchange(medibot, fields(subject, actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("doctors:read appointments:book"));
    }

    @Test
    void loginScopesAskedForAreLeftOffTheApiToken() throws Exception {
        Map<String, String> form = fields(subject, actor);
        form.put("scope", "openid doctors:read");

        fixture.exchange(medibot, form)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("doctors:read"));
    }

    @Test
    void anApiAgentPassDoesNotKnowIsRefusedEvenIfTheAgentHasIt() throws Exception {
        jdbc.update("update agents set allowed_resources = array_append(allowed_resources, 'https://legacy.example')"
                + " where id = ?", medibot.agent().id());
        Map<String, String> form = fields(subject, actor);
        form.put("resource", "https://legacy.example");

        fixture.exchange(medibot, form)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_target"))
                .andExpect(jsonPath("$.error_description").value("This API is not known to AgentPass"));
    }

    @Test
    void introspectionShowsWhoActs() throws Exception {
        String delegated = fixture.delegatedToken(medibot, subject, "doctors:read");

        fixture.introspect(delegated, API, API_SECRET)
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.sub").value(kasun.getId().toString()))
                .andExpect(jsonPath("$.act.sub").value(medibot.agent().clientId()))
                .andExpect(jsonPath("$.aud").value(AgentFixture.RESOURCE));
    }

    @Test
    void discoveryPublishesTokenExchange() throws Exception {
        mvc.perform(get("/.well-known/openid-configuration"))
                .andExpect(jsonPath("$.grant_types_supported")
                        .value(hasItem("urn:ietf:params:oauth:grant-type:token-exchange")));
    }

    // The golden rule

    @Test
    void aRiskyScopeIsNeverExchangedAndNamesCiba() throws Exception {
        Map<String, String> form = fields(subject, actor);
        form.put("scope", "doctors:read payments:write");

        refused(fixture.exchange(medibot, form), "invalid_scope")
                .andExpect(jsonPath("$.error_description").value("use CIBA for payments:write"));
    }

    @Test
    void aScopeKasunNeverAllowedGivesNothingAndIsRefused() throws Exception {
        Map<String, String> form = fields(subject, actor);
        form.put("scope", "medicine:order");

        refused(fixture.exchange(medibot, form), "invalid_scope");
    }

    @Test
    void anAgentAskingForAScopeKasunDidNotAllowIsRefusedNotTrimmed() throws Exception {
        // Security checklist: Kasun allowed doctors:read and appointments:book; medicine:order is the agent's, not his.
        Map<String, String> form = fields(subject, actor);
        form.put("scope", "doctors:read medicine:order");

        refused(fixture.exchange(medibot, form), "invalid_scope")
                .andExpect(jsonPath("$.error_description").value("Not allowed by the user's consent: medicine:order"));

        assertThat(jdbc.queryForMap("select result, details->>'reason' as reason, scopes::text as scopes"
                + " from audit_events where event_type = 'token.exchange_denied' and user_id = ? and agent_id = ?",
                kasun.getId(), medibot.agent().id()))
                .containsEntry("result", "denied")
                .containsEntry("reason", "not_consented")
                .containsEntry("scopes", "{doctors:read,medicine:order}");
        assertThat(jdbc.queryForObject("select count(*) from audit_events where event_type = 'token.exchanged'"
                + " and user_id = ?", Integer.class, kasun.getId())).isZero();
    }

    @Test
    void aScopeTheAdminTookAwayIsRefusedEvenIfKasunAllowedIt() throws Exception {
        jdbc.update("update agents set allowed_scopes = array['openid', 'doctors:read', 'medicine:order',"
                + " 'payments:write'] where id = ?", medibot.agent().id());
        Map<String, String> form = fields(subject, actor);
        form.put("scope", "appointments:book");

        refused(fixture.exchange(medibot, form), "invalid_scope")
                .andExpect(jsonPath("$.error_description").value("The agent may not have: appointments:book"));
    }

    // The request

    @ParameterizedTest
    @ValueSource(strings = {"subject_token", "subject_token_type", "actor_token", "actor_token_type", "resource"})
    void everyFieldIsRequired(String missing) throws Exception {
        Map<String, String> form = fields(subject, actor);
        form.remove(missing);

        refused(fixture.exchange(medibot, form), "invalid_request");
    }

    @ParameterizedTest
    @ValueSource(strings = {"subject_token_type", "actor_token_type", "requested_token_type"})
    void onlyAccessTokensAreExchanged(String field) throws Exception {
        Map<String, String> form = fields(subject, actor);
        form.put(field, "urn:ietf:params:oauth:token-type:id_token");

        refused(fixture.exchange(medibot, form), "invalid_request");
    }

    @Test
    void anApiTheAgentMayNotUseIsRefused() throws Exception {
        Map<String, String> other = fields(subject, actor);
        other.put("resource", "https://payments.example.com");
        Map<String, String> audience = fields(subject, actor);
        audience.put("audience", "payments");

        refused(fixture.exchange(medibot, other), "invalid_target");
        refused(fixture.exchange(medibot, audience), "invalid_target");
    }

    // The actor

    @Test
    void anotherAgentsTokenIsNotThisAgentsActor() throws Exception {
        Registered other = fixture.registerMediBot(signupService.signup("o2-" + UUID.randomUUID() + "@example.com",
                "correct horse battery"));

        refused(fixture.exchange(medibot, fields(subject, fixture.actorToken(other))), "invalid_grant");
    }

    @Test
    void aPersonsTokenIsNotAnActor() throws Exception {
        refused(fixture.exchange(medibot, fields(subject, subject)), "invalid_grant");
    }

    // The subject

    @Test
    void aMachineTokenIsNotASubject() throws Exception {
        refused(fixture.exchange(medibot, fields(actor, actor)), "invalid_grant");
    }

    @Test
    void aDelegatedTokenCannotBeExchangedAgain() throws Exception {
        String delegated = fixture.delegatedToken(medibot, subject, null);

        refused(fixture.exchange(medibot, fields(delegated, actor)), "invalid_grant");
    }

    @Test
    void aTokenKasunGaveAnotherAppIsNotForThisAgent() throws Exception {
        refused(fixture.exchange(medibot, fields(appToken(), actor)), "invalid_grant");
    }

    @Test
    void aTokenKasunGaveAnotherAgentIsNotForThisAgent() throws Exception {
        Registered other = fixture.registerMediBot(signupService.signup("o3-" + UUID.randomUUID() + "@example.com",
                "correct horse battery"));
        String otherSubject = fixture.subjectToken(session, other, "doctors:read", "1h");

        refused(fixture.exchange(medibot, fields(otherSubject, actor)), "invalid_grant");
    }

    @Test
    void aForgedTokenIsRefused() throws Exception {
        String forged = subject.substring(0, subject.length() - 4) + "AAAA";

        refused(fixture.exchange(medibot, fields(forged, actor)), "invalid_grant");
        refused(fixture.exchange(medibot, fields(subject, "not-a-token")), "invalid_grant");
    }

    // The client and the consent

    @Test
    void aSuspendedAgentCannotExchange() throws Exception {
        agentService.suspend(kasun, medibot.agent().id(), "Test", "127.0.0.1");

        fixture.exchange(medibot, fields(subject, actor))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_client"));
    }

    @Test
    void withoutAConsentInForceThereIsNoToken() throws Exception {
        jdbc.update("update consents set created_at = now() - interval '2 days', expires_at = now() - interval '1 day'"
                + " where user_id = ?", kasun.getId());

        refused(fixture.exchange(medibot, fields(subject, actor)), "invalid_grant");
    }

    @Test
    void anAppCannotUseTokenExchange() throws Exception {
        String app = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(app, "App", ClientSecrets.hash("s"), List.of(), List.of("doctors:read"),
                List.of("client_credentials")));

        mvc.perform(post("/token").with(httpBasic(app, "s")).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("unauthorized_client"));
    }

    // Helpers

    /** Kasun's token for an ordinary app (not an agent). */
    private String appToken() throws Exception {
        String app = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(app, "App", ClientSecrets.hash("s"), List.of(AgentFixture.CALLBACK),
                List.of("openid", "doctors:read"), List.of("authorization_code")));
        appConsents.grant(kasun.getId(), app, List.of("openid", "doctors:read"));
        String verifier = "v".repeat(43);
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        String location = mvc.perform(get("/authorize").session(session)
                        .queryParam("response_type", "code").queryParam("client_id", app)
                        .queryParam("redirect_uri", AgentFixture.CALLBACK).queryParam("scope", "openid doctors:read")
                        .queryParam("code_challenge", challenge).queryParam("code_challenge_method", "S256"))
                .andReturn().getResponse().getHeader("Location");
        String code = UriComponentsBuilder.fromUriString(location).build()
                .getQueryParams().getFirst("code");
        return JsonPath.read(mvc.perform(post("/token").with(httpBasic(app, "s"))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "authorization_code").formField("code", code)
                        .formField("redirect_uri", AgentFixture.CALLBACK).formField("code_verifier", verifier))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.access_token");
    }

    private static ResultActions refused(ResultActions result, String error) throws Exception {
        return result.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.access_token").doesNotExist());
    }
}
