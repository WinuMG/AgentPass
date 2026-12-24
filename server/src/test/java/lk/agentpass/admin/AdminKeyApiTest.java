package lk.agentpass.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lk.agentpass.MovableClockConfig;
import lk.agentpass.MutableClock;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.keys.KeyService;
import lk.agentpass.keys.PublicKeySource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Rotating signing keys from the admin API (FR-17, Day 52). Shares {@code KeyRotationTest}'s context, so both start
 * every test from a single active key.
 */
@Import({TestcontainersConfiguration.class, MovableClockConfig.class})
@SpringBootTest
@AutoConfigureMockMvc
class AdminKeyApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private KeyService keyService;

    @Autowired
    private PublicKeySource publicKeys;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MutableClock clock;

    private User admin;
    private MockHttpSession adminSession;

    @BeforeEach
    void setUp() {
        jdbc.update("delete from signing_keys where status <> 'active'");
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("update signing_keys set created_at = ?, activated_at = ? where status = 'active'", now, now);
        publicKeys.invalidate();
        keyService.refreshActive();
        clock.advance(Duration.ofSeconds(1));
        admin = newUser("admin");
        jdbc.update("update users set is_admin = true where id = ?", admin.getId());
        adminSession = session(admin);
    }

    @Test
    void anAdminRotatesPromotesAndDeletesAKey() throws Exception {
        String oldKid = keyService.activeSigningKey().getKeyID();

        String created = mvc.perform(post("/admin/api/keys/rotate").session(adminSession).with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("next"))
                .andExpect(jsonPath("$.algorithm").value("ES256"))
                .andExpect(jsonPath("$.createdAt").isString())
                .andReturn().getResponse().getContentAsString();
        String nextKid = JsonPath.read(created, "$.kid");

        mvc.perform(post("/admin/api/keys/promote").session(adminSession).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("next_key_too_new"));
        mvc.perform(post("/admin/api/keys/promote?force=true").session(adminSession).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeKid").value(nextKid))
                .andExpect(jsonPath("$.retiredKid").value(oldKid));

        String list = mvc.perform(get("/admin/api/keys").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].kid").value(nextKid))
                .andExpect(jsonPath("$[0].status").value("active"))
                .andExpect(jsonPath("$[1].status").value("retired"))
                .andExpect(jsonPath("$[1].retiredAt").isString())
                .andReturn().getResponse().getContentAsString();
        // Only kids, statuses and times: no key material, public or private.
        assertThat(list).doesNotContain("\"d\"").doesNotContain("\"x\"").doesNotContain("privateKey")
                .doesNotContain("publicJwk");

        mvc.perform(delete("/admin/api/keys/" + nextKid).session(adminSession).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_retired"));
        mvc.perform(delete("/admin/api/keys/" + oldKid).session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/admin/api/keys/" + oldKid).session(adminSession).with(csrf()))
                .andExpect(status().isNotFound());

        assertThat(jdbc.queryForList("select event_type from audit_events where user_id = ?"
                + " and event_type like 'key.%' order by id", String.class, admin.getId()))
                .containsExactly("key.created", "key.promoted", "key.deleted");
        assertThat(jdbc.queryForObject("select details->>'forced' from audit_events where user_id = ?"
                + " and event_type = 'key.promoted'", String.class, admin.getId())).isEqualTo("true");
    }

    @Test
    void stepsOutOfOrderAre409() throws Exception {
        mvc.perform(post("/admin/api/keys/promote?force=true").session(adminSession).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("no_next_key"));
        mvc.perform(post("/admin/api/keys/rotate").session(adminSession).with(csrf()))
                .andExpect(status().isCreated());
        mvc.perform(post("/admin/api/keys/rotate").session(adminSession).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("next_key_exists"));
    }

    @Test
    void onlyAdminsManageKeys() throws Exception {
        MockHttpSession user = session(newUser("kasun"));

        mvc.perform(get("/admin/api/keys")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/api/keys").session(user)).andExpect(status().isForbidden());
        mvc.perform(post("/admin/api/keys/rotate").session(user).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/admin/api/keys/promote?force=true").session(user).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/api/keys/rotate").session(adminSession)).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from signing_keys", Integer.class)).isEqualTo(1);
    }

    private User newUser(String prefix) {
        return signupService.signup(prefix + "-" + UUID.randomUUID() + "@example.com", "correct horse battery");
    }

    private static MockHttpSession session(User user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        return session;
    }
}
