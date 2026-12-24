package lk.agentpass.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.authn.totp.TotpService;
import lk.agentpass.keys.KeyRotationService;
import lk.agentpass.keys.KeyService;
import lk.agentpass.keys.PublicKeySource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * A security change and its audit row are saved together or not at all (FR-15). Here the database refuses the row, as
 * it would when the disk is full, and the change must then be undone: never a change nobody can see afterwards.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ChangesNeedTheirAuditRowTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private UserRepository users;

    @Autowired
    private TotpService totp;

    @Autowired
    private KeyRotationService rotation;

    @Autowired
    private KeyService keyService;

    @Autowired
    private PublicKeySource publicKeys;

    private User user;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        jdbc.update("delete from signing_keys where status = 'next'");
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "password");
    }

    /** Other test classes share this database and expect exactly one signing key. */
    @AfterEach
    void leaveOneSigningKey() {
        jdbc.update("delete from signing_keys where status <> 'active'");
        publicKeys.invalidate();
        keyService.refreshActive();
    }

    @Test
    void aSignUp() {
        String email = "new-" + UUID.randomUUID() + "@example.com";

        refusing("user.registered", () -> signupService.signup(email, "correct horse battery"));

        assertThat(users.findByEmailIgnoreCase(email)).isEmpty();
    }

    @Test
    void aNewSigningKey() {
        refusing("key.created", () -> rotation.rotate(null));

        assertThat(keys("next")).isZero();
    }

    @Test
    void aPromotedSigningKey() {
        String next = rotation.rotate(null).kid();

        refusing("key.promoted", () -> rotation.promote(null, true));

        assertThat(statusOf(next)).isEqualTo("next");
        assertThat(keys("active")).isEqualTo(1);
    }

    @Test
    void aDeletedSigningKey() {
        String retired = jdbc.queryForObject("select kid from signing_keys where status = 'active'", String.class);
        rotation.rotate(null);
        rotation.promote(null, true);

        refusing("key.deleted", () -> rotation.deleteRetired(null, retired));

        assertThat(statusOf(retired)).isEqualTo("retired");
    }

    @Test
    void aDeletedPasskey() throws Exception {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into passkeys (id, user_id, credential_id, public_key, sign_count, name, created_at)
                values (?, ?, ?, ?, 0, 'Phone', now())""", id, user.getId(), bytes(id), bytes(id));

        refusingRequest("passkey.deleted", delete("/api/account/passkeys/" + id));

        assertThat(jdbc.queryForObject("select count(*) from passkeys where id = ?", Integer.class, id)).isEqualTo(1);
    }

    @Test
    void turningTwoStepLoginOn() throws Exception {
        String setup = mvc.perform(post("/api/account/totp/start").session(session).with(csrf()))
                .andReturn().getResponse().getContentAsString();
        String secret = JsonPath.<String>read(setup, "$.secret").replace(" ", "");

        refusingRequest("totp.enabled", codeTo("confirm", secret));

        assertThat(totp.isEnabled(user.getId())).isFalse();
    }

    @Test
    void turningTwoStepLoginOff() throws Exception {
        String secret = totp.newSecret();
        totp.enable(user.getId(), secret, 0);

        refusingRequest("totp.disabled", codeTo("disable", secret));

        assertThat(totp.isEnabled(user.getId())).isTrue();
    }

    // Helpers

    /** The change must fail while its audit row cannot be saved. */
    private void refusing(String eventType, ThrowingCallable change) {
        breakAudit(eventType);
        try {
            assertThatThrownBy(change).hasStackTraceContaining("test_disk_full");
        } finally {
            repairAudit();
        }
    }

    /** The same over HTTP, where the person is told to try again later ({@code web.OutageAnswers}). */
    private void refusingRequest(String eventType, MockHttpServletRequestBuilder request) throws Exception {
        breakAudit(eventType);
        try {
            mvc.perform(request.session(session).with(csrf())).andExpect(status().isServiceUnavailable());
        } finally {
            repairAudit();
        }
    }

    /** From now on the database has "no room" for rows of this event type. */
    private void breakAudit(String eventType) {
        jdbc.execute("""
                create function test_disk_full() returns trigger language plpgsql as $$
                begin raise exception 'test_disk_full' using errcode = 'disk_full'; end $$""");
        jdbc.execute("create trigger test_disk_full before insert on audit_events for each row when (new.event_type = '"
                + eventType + "') execute function test_disk_full()");
    }

    private void repairAudit() {
        jdbc.execute("drop function test_disk_full() cascade");
    }

    private static MockHttpServletRequestBuilder codeTo(String step, String secret) throws Exception {
        String code = new DefaultCodeGenerator(HashingAlgorithm.SHA1).generate(secret,
                Instant.now().getEpochSecond() / 30);
        return post("/api/account/totp/" + step).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}");
    }

    private int keys(String status) {
        Integer count = jdbc.queryForObject("select count(*) from signing_keys where status = ?", Integer.class,
                status);
        return count == null ? 0 : count;
    }

    private String statusOf(String kid) {
        return jdbc.queryForObject("select status from signing_keys where kid = ?", String.class, kid);
    }

    private static byte[] bytes(UUID id) {
        return id.toString().getBytes(StandardCharsets.UTF_8);
    }
}
