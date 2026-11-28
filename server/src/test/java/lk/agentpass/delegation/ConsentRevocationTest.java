package lk.agentpass.delegation;

import static lk.agentpass.delegation.AgentFixture.fields;
import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Kasun cancels MediBot's permission (FR-11, Day 28): the consent ends, and every token that stands on it stops at
 * once, not when it would expire.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.introspection-clients=" + TokenExchangeTest.API)
@AutoConfigureMockMvc
class ConsentRevocationTest {

    private static final String API = TokenExchangeTest.API;
    private static final String API_SECRET = TokenExchangeTest.API_SECRET;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    private AgentFixture fixture;
    private User owner;
    private User kasun;
    private MockHttpSession session;
    private Registered medibot;
    private String subject;
    private String delegated;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new AgentFixture(mvc, agentService);
        owner = signupService.signup("owner-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        kasun = signupService.signup("kasun-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = loggedIn(kasun);
        medibot = fixture.registerMediBot(owner);
        subject = fixture.subjectToken(session, medibot, "openid doctors:read appointments:book", "1d");
        delegated = fixture.delegatedToken(medibot, subject, "appointments:book");
        if (!clients.existsById(API)) {
            clients.save(Client.confidential(API, "MediBot MCP", ClientSecrets.hash(API_SECRET), List.of(),
                    List.of(), List.of()));
        }
    }

    @Test
    void revokingStopsTheAgentAtOnce() throws Exception {
        fixture.introspect(delegated, API, API_SECRET).andExpect(jsonPath("$.active").value(true));

        mvc.perform(post("/api/account/agents/" + consentId() + "/revoke").session(session).with(csrf()))
                .andExpect(status().isNoContent());

        fixture.exchange(medibot, fields(subject, fixture.actorToken(medibot)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
        fixture.introspect(delegated, API, API_SECRET).andExpect(jsonPath("$.active").value(false));
        fixture.introspect(subject, API, API_SECRET).andExpect(jsonPath("$.active").value(false));
        mvc.perform(get("/userinfo").header("Authorization", "Bearer " + subject))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void theDatabaseStillSaysRevokedWhenRedisForgets() throws Exception {
        UUID consent = consentId();
        mvc.perform(post("/api/account/agents/" + consent + "/revoke").session(session).with(csrf()))
                .andExpect(status().isNoContent());
        Set<String> keys = redis.keys("*consent*" + consent);
        assertThat(keys).isNotEmpty();
        redis.delete(keys);

        fixture.introspect(delegated, API, API_SECRET).andExpect(jsonPath("$.active").value(false));
    }

    @Test
    void theConnectedAgentsPageListsWhatMayActNow() throws Exception {
        mvc.perform(get("/api/account/agents").session(session))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].consentId").value(consentId().toString()))
                .andExpect(jsonPath("$[0].agentName").value("MediBot"))
                .andExpect(jsonPath("$[0].ownerEmail").value(owner.getEmail()))
                .andExpect(jsonPath("$[0].scopes[1].description").value("See the list of doctors"))
                .andExpect(jsonPath("$[0].riskyScopes[0].name").value("payments:write"))
                .andExpect(jsonPath("$[0].agentActive").value(true));

        mvc.perform(post("/api/account/agents/" + consentId() + "/revoke").session(session).with(csrf()));

        mvc.perform(get("/api/account/agents").session(session)).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void nobodyElseCanRevokeKasunsConsentAndTheAnswerSaysNothing() throws Exception {
        User other = signupService.signup("other-" + UUID.randomUUID() + "@example.com", "correct horse battery");

        mvc.perform(post("/api/account/agents/" + consentId() + "/revoke").session(loggedIn(other)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/account/agents/" + UUID.randomUUID() + "/revoke").session(session).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/account/agents/" + consentId() + "/revoke").with(csrf()))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/account/agents/" + consentId() + "/revoke").session(session))
                .andExpect(status().isForbidden());
        fixture.introspect(delegated, API, API_SECRET).andExpect(jsonPath("$.active").value(true));
    }

    @Test
    void revokingTwiceIsFineAndAuditedOnce() throws Exception {
        UUID consent = consentId();
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/account/agents/" + consent + "/revoke").session(session).with(csrf()))
                    .andExpect(status().isNoContent());
        }

        assertThat(jdbc.queryForList("select details::text from audit_events where event_type = 'consent.revoked'"
                + " and user_id = ?", String.class, kasun.getId()))
                .singleElement().asString().contains("\"revoked_by\": \"user\"").contains(consent.toString());
    }

    @Test
    void anAdminCanRevokeToo() throws Exception {
        User admin = signupService.signup("admin-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        jdbc.update("update users set is_admin = true where id = ?", admin.getId());
        MockHttpSession adminSession = loggedIn(admin);
        adminSession.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");

        mvc.perform(get("/admin/api/consents").session(adminSession).queryParam("search", kasun.getEmail()))
                .andExpect(jsonPath("$.items[0].id").value(consentId().toString()))
                .andExpect(jsonPath("$.items[0].status").value("active"))
                .andExpect(jsonPath("$.items[0].agentName").value("MediBot"));
        mvc.perform(post("/admin/api/consents/" + consentId() + "/revoke").session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());

        fixture.introspect(delegated, API, API_SECRET).andExpect(jsonPath("$.active").value(false));
        mvc.perform(get("/admin/api/consents").session(adminSession).queryParam("search", kasun.getEmail()))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/admin/api/consents").session(adminSession).queryParam("search", kasun.getEmail())
                        .queryParam("status", "all"))
                .andExpect(jsonPath("$.items[0].status").value("revoked"));
        assertThat(jdbc.queryForObject("select details::text from audit_events where event_type = 'consent.revoked'"
                + " and user_id = ?", String.class, kasun.getId()))
                .contains("\"revoked_by\": \"admin\"").contains(admin.getId().toString());
        mvc.perform(post("/admin/api/consents/" + UUID.randomUUID() + "/revoke").session(adminSession).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void aNewConsentStopsTheTokensOfTheOneItReplaces() throws Exception {
        fixture.subjectToken(session, medibot, "openid doctors:read appointments:book medicine:order", "1h");

        fixture.introspect(delegated, API, API_SECRET).andExpect(jsonPath("$.active").value(false));
        fixture.introspect(subject, API, API_SECRET).andExpect(jsonPath("$.active").value(false));
    }

    @Test
    void deletingTheAgentStopsItsTokens() throws Exception {
        agentService.delete(owner, medibot.agent().id(), "127.0.0.1");

        fixture.introspect(delegated, API, API_SECRET).andExpect(jsonPath("$.active").value(false));
    }

    private UUID consentId() {
        return jdbc.queryForObject("select id from consents where user_id = ? order by created_at desc limit 1",
                UUID.class, kasun.getId());
    }
}
