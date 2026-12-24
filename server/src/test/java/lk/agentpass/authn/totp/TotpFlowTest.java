package lk.agentpass.authn.totp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.MfaPending;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.keys.SecretBox;
import lk.agentpass.keys.SecretBoxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Two-step login with TOTP end to end (FR-08, Day 18): setup, the login's second step, replays and limits.
 * Codes come from the same library an authenticator app uses.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class TotpFlowTest {

    private static final String PASSWORD = "correct horse battery";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private TotpService totp;

    @Autowired
    private TotpSecretRepository secrets;

    @Autowired
    private SecretBox secretBox;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbc;

    private User user;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", PASSWORD);
        Set<String> keys = redis.keys("*-fail:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    // Setup

    @Test
    void setupNeedsARecentLogin() throws Exception {
        mvc.perform(post("/api/account/totp/start").with(csrf())).andExpect(status().isUnauthorized());
        MockHttpSession oldLogin = session(user, Instant.now().minus(Duration.ofMinutes(11)));
        mvc.perform(post("/api/account/totp/start").session(oldLogin).with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("reauth_required"));
    }

    @Test
    void startGivesTheSecretForTypingAndTheLink() throws Exception {
        MockHttpSession session = session(user);

        mvc.perform(post("/api/account/totp/start").session(session).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.secret").value(matchesPattern("([A-Z2-7]{4} ){7}[A-Z2-7]{4}")))
                .andExpect(jsonPath("$.otpauthUri").value(startsWith("otpauth://totp/AgentPass%3A")));

        assertThat(session.getAttribute(SessionKeys.TOTP_PENDING)).isInstanceOf(PendingTotpSetup.class);
    }

    @Test
    void theQrCodeIsAnUncachedPngOfThePendingSecret() throws Exception {
        MockHttpSession session = session(user);
        mvc.perform(get("/api/account/totp/qr").session(session)).andExpect(status().isNotFound());
        startSetup(session);

        byte[] png = mvc.perform(get("/api/account/totp/qr").session(session))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(png).startsWith(0x89, 'P', 'N', 'G');
    }

    @Test
    void theFirstRightCodeTurnsTwoStepLoginOn() throws Exception {
        MockHttpSession session = session(user);
        String secret = startSetup(session);
        long step = currentStep();

        confirm(session, "000000").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_code"));
        confirm(session, codeAt(secret, step)).andExpect(status().isOk())
                .andExpect(jsonPath("$.totpEnabled").value(true));

        TotpSecret row = secrets.findById(user.getId()).orElseThrow();
        assertThat(row.isEnabled()).isTrue();
        assertThat(row.getLastUsedStep()).isEqualTo(step);
        assertThat(new String(row.getSecretEncrypted(), StandardCharsets.ISO_8859_1)).doesNotContain(secret);
        assertThat(session.getAttribute(SessionKeys.TOTP_PENDING)).isNull();
        assertThat(session.getAttribute(SessionKeys.LOGIN_METHOD)).isEqualTo("password+totp");
        mvc.perform(get("/api/account").session(session)).andExpect(jsonPath("$.totpEnabled").value(true));
        mvc.perform(post("/api/account/totp/start").session(session).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("totp_already_enabled"));
    }

    @Test
    void aSetupExpires() throws Exception {
        MockHttpSession session = session(user);
        String secret = startSetup(session);
        String sealed = totp.sealPending(user.getId(), secret);
        session.setAttribute(SessionKeys.TOTP_PENDING,
                new PendingTotpSetup(sealed, Instant.now().minus(Duration.ofMinutes(11)), 0));

        confirm(session, code(secret, 0)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("setup_expired"));
        assertThat(totp.isEnabled(user.getId())).isFalse();
    }

    @Test
    void fiveWrongSetupCodesEndTheSetup() throws Exception {
        MockHttpSession session = session(user);
        String secret = startSetup(session);
        for (int i = 0; i < 4; i++) {
            confirm(session, "000000").andExpect(jsonPath("$.code").value("invalid_code"));
        }

        confirm(session, "000000").andExpect(jsonPath("$.code").value("setup_expired"));
        confirm(session, code(secret, 0)).andExpect(jsonPath("$.code").value("setup_expired"));
    }

    @Test
    void anEncryptedSecretOpensOnlyForItsOwnUser() {
        String secret = totp.newSecret();
        totp.enable(user.getId(), secret, 0);
        byte[] stored = secrets.findById(user.getId()).orElseThrow().getSecretEncrypted();

        byte[] opened = secretBox.decrypt(stored, TotpService.context(user.getId()));
        assertThat(new String(opened, StandardCharsets.US_ASCII)).isEqualTo(secret);
        assertThatThrownBy(() -> secretBox.decrypt(stored, TotpService.context(UUID.randomUUID())))
                .isInstanceOf(SecretBoxException.class);
    }

    @Test
    void turningItOffNeedsACurrentCode() throws Exception {
        String secret = enableTotp();
        MockHttpSession session = session(user);

        disable(session, "000000").andExpect(status().isBadRequest());
        disable(session, code(secret, 1)).andExpect(status().isNoContent());

        assertThat(totp.isEnabled(user.getId())).isFalse();
        disable(session, code(secret, 1)).andExpect(status().isConflict());
    }

    @Test
    void failedAttemptsToTurnItOffAreInTheAuditLog() throws Exception {
        enableTotp();
        MockHttpSession session = session(user);

        for (int i = 0; i < 5; i++) {
            disable(session, "000000").andExpect(status().isBadRequest());
        }
        disable(session, "000000").andExpect(status().isTooManyRequests());

        assertThat(jdbc.queryForList("select result || ':' || (details->>'reason') from audit_events"
                + " where event_type = 'totp.disabled' and user_id = ? order by id", String.class, user.getId()))
                .containsExactly("failure:bad_code", "failure:bad_code", "failure:bad_code", "failure:bad_code",
                        "failure:bad_code", "blocked:too_many_attempts");
        assertThat(totp.isEnabled(user.getId())).isTrue();
    }

    // Login

    @Test
    void aRightPasswordAsksForTheCodeAndLogsNobodyIn() throws Exception {
        enableTotp();
        MockHttpSession browser = new MockHttpSession();

        login(browser).andExpect(status().isOk()).andExpect(jsonPath("$.next").value("/mfa"));

        assertThat(browser.getAttribute(SessionKeys.USER_ID)).isNull();
        assertThat(browser.getAttribute(SessionKeys.MFA_PENDING)).isInstanceOf(MfaPending.class);
        mvc.perform(get("/api/account").session(browser)).andExpect(status().isUnauthorized());
        mvc.perform(get("/authorize").session(browser).queryParam("client_id", "x"))
                .andExpect(status().isFound());
    }

    @Test
    void whoeverWasLoggedInBeforeIsLoggedOutAtTheSecondStep() throws Exception {
        enableTotp();
        User other = signupService.signup("other-" + UUID.randomUUID() + "@example.com", PASSWORD);
        MockHttpSession browser = session(other);

        login(browser).andExpect(jsonPath("$.next").value("/mfa"));

        assertThat(browser.getAttribute(SessionKeys.USER_ID)).isNull();
        mvc.perform(get("/api/account").session(browser)).andExpect(status().isUnauthorized());
    }

    @Test
    void theRightCodeFinishesTheLogin() throws Exception {
        String secret = enableTotp();
        MockHttpSession browser = new MockHttpSession();
        browser.setAttribute(SessionKeys.CONTINUE, "/authorize?client_id=test-app");
        login(browser);
        String idBefore = browser.getId();

        mfa(browser, code(secret, 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("/authorize?client_id=test-app"))
                .andExpect(cookie().exists("XSRF-TOKEN"));

        assertThat(browser.getId()).isNotEqualTo(idBefore);
        assertThat(browser.getAttribute(SessionKeys.USER_ID)).isEqualTo(user.getId());
        assertThat(browser.getAttribute(SessionKeys.LOGIN_METHOD)).isEqualTo("password+totp");
        assertThat(browser.getAttribute(SessionKeys.MFA_PENDING)).isNull();
    }

    @Test
    void aCodeWorksOnlyOnce() throws Exception {
        String secret = enableTotp();
        MockHttpSession first = new MockHttpSession();
        login(first);
        mfa(first, code(secret, 1)).andExpect(status().isOk());

        MockHttpSession second = new MockHttpSession();
        login(second);
        mfa(second, code(secret, 1)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_code"));
        // The code from setup cannot be reused either.
        mfa(second, code(secret, 0)).andExpect(jsonPath("$.code").value("invalid_code"));
    }

    @Test
    void fiveWrongCodesSendTheUserBackToLogin() throws Exception {
        String secret = enableTotp();
        MockHttpSession browser = new MockHttpSession();
        login(browser);
        for (int i = 0; i < 4; i++) {
            mfa(browser, "000000").andExpect(jsonPath("$.code").value("invalid_code"));
        }

        mfa(browser, "000000").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("mfa_restart"));
        mfa(browser, code(secret, 1)).andExpect(jsonPath("$.code").value("mfa_expired"));
        assertThat(browser.getAttribute(SessionKeys.USER_ID)).isNull();
    }

    @Test
    void wrongCodesAreCountedPerAccountAcrossLogins() throws Exception {
        String secret = enableTotp();
        for (int login = 0; login < 3; login++) {
            MockHttpSession browser = new MockHttpSession();
            login(browser);
            mfa(browser, "000000");
            mfa(browser, "000000");
        }
        MockHttpSession browser = new MockHttpSession();
        login(browser);

        mfa(browser, code(secret, 1)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"));
        assertThat(browser.getAttribute(SessionKeys.USER_ID)).isNull();
    }

    @Test
    void theSecondStepExpires() throws Exception {
        String secret = enableTotp();
        MockHttpSession browser = new MockHttpSession();
        login(browser);
        browser.setAttribute(SessionKeys.MFA_PENDING,
                new MfaPending(user.getId(), user.getEmail(), Instant.now().minus(Duration.ofMinutes(6)), 0));

        mfa(browser, code(secret, 1)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("mfa_expired"));
        mfa(new MockHttpSession(), code(secret, 1)).andExpect(jsonPath("$.code").value("mfa_expired"));
    }

    @Test
    void anAccountDisabledDuringTheSecondStepCannotFinish() throws Exception {
        String secret = enableTotp();
        MockHttpSession browser = new MockHttpSession();
        login(browser);
        jdbc.update("update users set disabled = true where id = ?", user.getId());

        mfa(browser, code(secret, 1)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("mfa_restart"));
    }

    @Test
    void twoParallelLoginsWithOneCodeLetOnlyOneIn() throws Exception {
        String secret = enableTotp();
        MockHttpSession first = new MockHttpSession();
        MockHttpSession second = new MockHttpSession();
        login(first);
        login(second);
        String code = code(secret, 1);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (MockHttpSession browser : List.of(first, second)) {
                results.add(executor.submit(() -> {
                    start.await();
                    return mfa(browser, code).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();

            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(200, 401);
        } finally {
            executor.shutdownNow();
        }
    }

    // Helpers

    /** Turns TOTP on directly (step 0 used); returns the secret. */
    @Test
    void anAdminWhoCameFromTheConsoleIsSentBackThereAfterTheCode() throws Exception {
        // The console's "Open AgentPass login" link is /login?to=console; the login page passes "to" along.
        jdbc.update("update users set is_admin = true where id = ?", user.getId());
        String secret = enableTotp();
        MockHttpSession browser = new MockHttpSession();
        mvc.perform(post("/api/auth/login").session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD
                                + "\",\"to\":\"console\"}"))
                .andExpect(jsonPath("$.next").value("/mfa"));

        mfa(browser, code(secret, 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("http://localhost:5173"));
        // Who else gets the account page (normal users, password-only admins, any other "to") is SessionLoginTest.
    }

    private String enableTotp() {
        String secret = totp.newSecret();
        totp.enable(user.getId(), secret, currentStep() - 5);
        return secret;
    }

    private String startSetup(MockHttpSession session) throws Exception {
        String body = mvc.perform(post("/api/account/totp/start").session(session).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.<String>read(body, "$.secret").replace(" ", "");
    }

    private ResultActions confirm(MockHttpSession session, String code) throws Exception {
        return mvc.perform(post("/api/account/totp/confirm").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"));
    }

    private ResultActions disable(MockHttpSession session, String code) throws Exception {
        return mvc.perform(post("/api/account/totp/disable").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"));
    }

    private ResultActions login(MockHttpSession browser) throws Exception {
        return mvc.perform(post("/api/auth/login").session(browser).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"));
    }

    private ResultActions mfa(MockHttpSession browser, String code) throws Exception {
        return mvc.perform(post("/api/auth/mfa/totp").session(browser).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"));
    }

    /** The code for the current 30-second step plus {@code offset} (0 or 1 stay valid for at least 30 s). */
    private static String code(String secret, long offset) throws Exception {
        return codeAt(secret, currentStep() + offset);
    }

    private static String codeAt(String secret, long step) throws Exception {
        return new DefaultCodeGenerator(HashingAlgorithm.SHA1, 6).generate(secret, step);
    }

    private static long currentStep() {
        return Instant.now().getEpochSecond() / 30;
    }

    private static MockHttpSession session(User user) {
        return session(user, Instant.now());
    }

    private static MockHttpSession session(User user, Instant authTime) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, authTime);
        session.setAttribute(SessionKeys.LOGIN_METHOD, "password");
        return session;
    }
}
