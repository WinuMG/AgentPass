package lk.agentpass.authn.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.yubico.webauthn.RelyingParty;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.authn.totp.TotpService;
import lk.agentpass.config.AgentPassProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Passkeys end to end (FR-07, Days 16–17): the real endpoints and the real Yubico checks, with
 * {@link SoftwareAuthenticator} playing the device.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.webauthn.max-passkeys-per-user=3")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class PasskeyFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private UserRepository users;

    @Autowired
    private PasskeyRepository passkeys;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TotpService totp;

    private User user;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        // MockMvc always calls from 127.0.0.1, so the per-IP failure counter must start at zero.
        Set<String> keys = redis.keys("login-fail:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    // Day 16: add a passkey

    @Test
    void startNeedsALogin() throws Exception {
        mvc.perform(post("/api/auth/passkey/register/start").with(csrf()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("not_logged_in"));
    }

    @Test
    void startNeedsARecentLogin() throws Exception {
        MockHttpSession oldLogin = session(user, Instant.now().minus(Duration.ofMinutes(11)));

        mvc.perform(post("/api/auth/passkey/register/start").session(oldLogin).with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("reauth_required"));
    }

    @Test
    void optionsFollowTheDesignDecisions() throws Exception {
        MockHttpSession session = session(user);

        String options = startRegistration(session);

        assertThat(JsonPath.<String>read(options, "$.rp.id")).isEqualTo("localhost");
        assertThat(JsonPath.<String>read(options, "$.rp.name")).isEqualTo("AgentPass");
        assertThat(JsonPath.<String>read(options, "$.user.name")).isEqualTo(user.getEmail());
        byte[] handle = SoftwareAuthenticator.base64UrlDecode(JsonPath.read(options, "$.user.id"));
        assertThat(UserHandles.userId(new com.yubico.webauthn.data.ByteArray(handle))).contains(user.getId());
        assertThat(JsonPath.<String>read(options, "$.authenticatorSelection.residentKey")).isEqualTo("required");
        assertThat(JsonPath.<String>read(options, "$.authenticatorSelection.userVerification"))
                .isEqualTo("required");
        assertThat(JsonPath.<String>read(options, "$.attestation")).isEqualTo("none");
        assertThat(options).doesNotContain("authenticatorAttachment").doesNotContain("\"publicKey\"");
        assertThat(JsonPath.<String>read(options, "$.challenge")).isNotBlank();
    }

    @Test
    void theCeremonyStaysOnTheServerForFiveMinutes() throws Exception {
        MockHttpSession session = session(user);

        String options = startRegistration(session);

        String id = (String) session.getAttribute(SessionKeys.PASSKEY_REGISTRATION);
        String key = PasskeyService.REGISTRATION_PREFIX + id;
        assertThat(redis.getExpire(key)).isBetween(1L, 300L);
        assertThat(redis.opsForValue().get(key)).contains(user.getId().toString());
        assertThat(id).doesNotContain(JsonPath.<String>read(options, "$.challenge"));
    }

    @Test
    void addingAPasskeySavesOnlyThePublicPart() throws Exception {
        MockHttpSession session = session(user);
        SoftwareAuthenticator device = new SoftwareAuthenticator();

        String body = register(session, device, "Work laptop")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Work laptop"))
                .andExpect(jsonPath("$.backedUp").value(true))
                .andReturn().getResponse().getContentAsString();

        Passkey saved = passkeys.findByUserIdOrderByCreatedAt(user.getId()).getFirst();
        assertThat(saved.getCredentialId()).isEqualTo(device.credentialId);
        assertThat(saved.getPublicKey()).hasSizeGreaterThan(64);
        assertThat(saved.getSignCount()).isZero();
        assertThat(saved.getTransports()).containsExactly("hybrid", "internal");
        assertThat(saved.isBackupEligible()).isTrue();
        assertThat(saved.isBackupState()).isTrue();
        assertThat(saved.isUvInitialized()).isTrue();
        assertThat(saved.getAaguid()).as("all-zero AAGUID is stored as unknown").isNull();
        assertThat(body).doesNotContain(SoftwareAuthenticator.base64Url(device.credentialId))
                .doesNotContain("publicKey").doesNotContain("credentialId");
    }

    @Test
    void aSecondPasskeyIsNotOfferedTheSameDeviceAgain() throws Exception {
        MockHttpSession session = session(user);
        SoftwareAuthenticator device = new SoftwareAuthenticator();
        register(session, device, null).andExpect(status().isCreated());

        String options = startRegistration(session);

        assertThat(JsonPath.<List<String>>read(options, "$.excludeCredentials[*].id"))
                .containsExactly(SoftwareAuthenticator.base64Url(device.credentialId));
        assertThat(JsonPath.<List<String>>read(options, "$.excludeCredentials[0].transports"))
                .containsExactlyInAnyOrder("hybrid", "internal");
    }

    @Test
    void theSameDeviceCannotBeRegisteredTwice() throws Exception {
        MockHttpSession session = session(user);
        SoftwareAuthenticator device = new SoftwareAuthenticator();
        register(session, device, null).andExpect(status().isCreated());

        register(session, device, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("passkey_exists"));
    }

    @Test
    void theSameDeviceRegisteredTwiceAtOnceIsAddedOnceAndTheOtherIsToldSo() throws Exception {
        for (int round = 0; round < 5; round++) {
            User owner = signupService.signup("race-" + UUID.randomUUID() + "@example.com", "correct horse battery");
            SoftwareAuthenticator device = new SoftwareAuthenticator();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> answers = new ArrayList<>();
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                for (int i = 0; i < 2; i++) {
                    MockHttpSession session = session(owner);
                    String credential = device.register(startRegistration(session));
                    answers.add(pool.submit(() -> {
                        start.await();
                        return finishRegistration(session, credential, null).andReturn().getResponse().getStatus();
                    }));
                }
                start.countDown();
                assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactlyInAnyOrder(201, 409);
            }
            assertThat(passkeys.countByUserId(owner.getId())).isEqualTo(1);
        }
    }

    @Test
    void aDeviceAddedByAnotherRequestDuringTheChecksIsAlreadyRegistered(@Autowired RelyingParty relyingParty,
            @Autowired PasskeyCeremonies ceremonies, @Autowired JsonMapper json, @Autowired Clock clock,
            @Autowired AgentPassProperties properties, @Autowired AuditService audit,
            @Autowired PlatformTransactionManager transactions) throws Exception {
        SoftwareAuthenticator device = new SoftwareAuthenticator();
        MockHttpSession late = session(user);
        String answer = device.register(startRegistration(late));
        register(session(user), device, null).andExpect(status().isCreated());
        // The late request asked whether the device is known just before the other one saved it.
        PasskeyRepository asked = mock(PasskeyRepository.class, delegatesTo(passkeys));
        doReturn(Optional.empty()).doAnswer(delegatesTo(passkeys)).when(asked).findByCredentialId(any());
        PasskeyService service = new PasskeyService(relyingParty, asked, users, ceremonies, json, clock, properties,
                audit, transactions);

        assertThat(service.finishRegistration(late, user.getId(), answer, null))
                .isInstanceOf(PasskeyService.Registration.AlreadyRegistered.class);
    }

    @Test
    void finishWithoutStartFails() throws Exception {
        finishRegistration(session(user), new SoftwareAuthenticator().register(fakeOptions()), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("passkey_registration_failed"));
    }

    @Test
    void aStartedRegistrationCanBeFinishedOnce() throws Exception {
        MockHttpSession session = session(user);
        String answer = new SoftwareAuthenticator().register(startRegistration(session));
        finishRegistration(session, answer, null).andExpect(status().isCreated());

        finishRegistration(session, answer, null).andExpect(status().isBadRequest());
        assertThat(passkeys.countByUserId(user.getId())).isEqualTo(1);
    }

    @Test
    void anotherUsersRegistrationCannotBeFinished() throws Exception {
        MockHttpSession victim = session(user);
        String options = startRegistration(victim);
        User attacker = signupService.signup("other-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        MockHttpSession attackerSession = session(attacker);
        attackerSession.setAttribute(SessionKeys.PASSKEY_REGISTRATION,
                victim.getAttribute(SessionKeys.PASSKEY_REGISTRATION));

        finishRegistration(attackerSession, new SoftwareAuthenticator().register(options), null)
                .andExpect(status().isBadRequest());
        assertThat(passkeys.countByUserId(attacker.getId())).isZero();
        assertThat(passkeys.countByUserId(user.getId())).isZero();
    }

    @Test
    void aPasskeyMadeOnAnotherSiteIsRefused() throws Exception {
        MockHttpSession session = session(user);
        SoftwareAuthenticator phished = new SoftwareAuthenticator();
        phished.origin = "https://agentpass-login.evil.example";

        finishRegistration(session, phished.register(startRegistration(session)), null)
                .andExpect(status().isBadRequest());
        SoftwareAuthenticator wrongRp = new SoftwareAuthenticator();
        wrongRp.rpId = "evil.example";
        finishRegistration(session, wrongRp.register(startRegistration(session)), null)
                .andExpect(status().isBadRequest());
        assertThat(passkeys.countByUserId(user.getId())).isZero();
    }

    @Test
    void aPasskeyWithoutUserVerificationIsRefused() throws Exception {
        MockHttpSession session = session(user);
        SoftwareAuthenticator touchOnly = new SoftwareAuthenticator();
        touchOnly.userVerified = false;

        finishRegistration(session, touchOnly.register(startRegistration(session)), null)
                .andExpect(status().isBadRequest());
        assertThat(passkeys.countByUserId(user.getId())).isZero();
    }

    @Test
    void theNumberOfPasskeysIsLimited() throws Exception {
        MockHttpSession session = session(user);
        for (int i = 0; i < 3; i++) {
            register(session, new SoftwareAuthenticator(), null).andExpect(status().isCreated());
        }

        mvc.perform(post("/api/auth/passkey/register/start").session(session).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("too_many_passkeys"));
    }

    @Test
    void aTooLongNameIsRefused() throws Exception {
        MockHttpSession session = session(user);

        register(session, new SoftwareAuthenticator(), "x".repeat(101))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));
    }

    @Test
    void bothStepsNeedTheCsrfToken() throws Exception {
        MockHttpSession session = session(user);

        mvc.perform(post("/api/auth/passkey/register/start").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/passkey/register/finish").session(session)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
    }

    // Day 16: list and delete

    @Test
    void theListShowsNamesAndDatesOnly() throws Exception {
        MockHttpSession session = session(user);
        register(session, new SoftwareAuthenticator(), "Phone").andExpect(status().isCreated());

        String body = mvc.perform(get("/api/account/passkeys").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Phone"))
                .andExpect(jsonPath("$[0].createdAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("credential").doesNotContain("publicKey").doesNotContain("signCount");
        mvc.perform(get("/api/account/passkeys")).andExpect(status().isUnauthorized());
    }

    @Test
    void onlyTheOwnerCanDeleteAPasskey() throws Exception {
        MockHttpSession session = session(user);
        register(session, new SoftwareAuthenticator(), null).andExpect(status().isCreated());
        UUID id = passkeys.findByUserIdOrderByCreatedAt(user.getId()).getFirst().getId();
        User other = signupService.signup("other-" + UUID.randomUUID() + "@example.com", "correct horse battery");

        mvc.perform(delete("/api/account/passkeys/" + id).session(session(other)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/account/passkeys/" + id).session(session)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/account/passkeys/" + id).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(passkeys.findById(id)).isEmpty();
    }

    @Test
    void theLastWayToLogInCannotBeDeleted() throws Exception {
        MockHttpSession session = session(user);
        register(session, new SoftwareAuthenticator(), null).andExpect(status().isCreated());
        register(session, new SoftwareAuthenticator(), null).andExpect(status().isCreated());
        jdbc.update("update users set password_hash = null where id = ?", user.getId());
        List<Passkey> mine = passkeys.findByUserIdOrderByCreatedAt(user.getId());

        mvc.perform(delete("/api/account/passkeys/" + mine.get(0).getId()).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/account/passkeys/" + mine.get(1).getId()).session(session).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("last_login_method"));
    }

    // Day 17: log in with a passkey

    @Test
    void aPasskeyLogsInLikeAPassword() throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        device.signCount = 1;
        MockHttpSession browser = new MockHttpSession();
        String idBefore = browser.getId();

        String options = startLogin(browser);
        assertThat(JsonPath.<String>read(options, "$.userVerification")).isEqualTo("required");
        assertThat(JsonPath.<String>read(options, "$.rpId")).isEqualTo("localhost");
        assertThat(options).doesNotContain("allowCredentials\":[{");

        finishLogin(browser, device.login(options))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("/account"))
                .andExpect(cookie().exists("XSRF-TOKEN"));

        assertThat(browser.getId()).isNotEqualTo(idBefore);
        assertThat(browser.getAttribute(SessionKeys.USER_ID)).isEqualTo(user.getId());
        assertThat(browser.getAttribute(SessionKeys.AUTH_TIME)).isInstanceOf(Instant.class);
        assertThat(browser.getAttribute(SessionKeys.LOGIN_METHOD)).isEqualTo("passkey");
        mvc.perform(get("/api/account").session(browser))
                .andExpect(jsonPath("$.loginMethod").value("passkey"));
        Passkey used = passkeys.findByUserIdOrderByCreatedAt(user.getId()).getFirst();
        assertThat(used.getSignCount()).isEqualTo(1);
        assertThat(used.getLastUsedAt()).isNotNull();
    }

    @Test
    void aPasskeyLoginReturnsToAuthorize() throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        MockHttpSession browser = new MockHttpSession();
        browser.setAttribute(SessionKeys.CONTINUE, "/authorize?response_type=code&client_id=test-app");

        finishLogin(browser, device.login(startLogin(browser)))
                .andExpect(jsonPath("$.next").value("/authorize?response_type=code&client_id=test-app"));
    }

    @Test
    void everyFailureGetsTheSameAnswer() throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        SoftwareAuthenticator stranger = new SoftwareAuthenticator();
        stranger.register(fakeOptions());
        device.corruptSignature = true;

        String badSignature = refusedLogin(device);
        String unknownPasskey = refusedLogin(stranger);
        device.corruptSignature = false;
        device.userHandleOverride = UserHandles.of(UUID.randomUUID()).getBytes();
        String otherUserHandle = refusedLogin(device);
        device.userHandleOverride = null;
        device.origin = "https://evil.example";
        String phished = refusedLogin(device);

        assertThat(List.of(unknownPasskey, otherUserHandle, phished)).containsOnly(badSignature);
    }

    @Test
    void aCounterThatGoesBackwardsIsRefusedAndLogged(CapturedOutput output) throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        device.signCount = 5;
        MockHttpSession browser = new MockHttpSession();
        finishLogin(browser, device.login(startLogin(browser))).andExpect(status().isOk());

        device.signCount = 3;
        refusedLogin(device);

        Passkey passkey = passkeys.findByUserIdOrderByCreatedAt(user.getId()).getFirst();
        assertThat(passkey.getSignCount()).isEqualTo(5);
        assertThat(output).contains("Passkey " + passkey.getId() + " of user " + user.getId()
                + " sent a signature counter that did not increase");
    }

    @Test
    void aDisabledUserCannotLogInWithAPasskey() throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        jdbc.update("update users set disabled = true where id = ?", user.getId());

        refusedLogin(device);
    }

    @Test
    void aPasskeyLoginSkipsTheTotpStep() throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        totp.enable(user.getId(), totp.newSecret(), 0);
        MockHttpSession browser = new MockHttpSession();

        finishLogin(browser, device.login(startLogin(browser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("/account"));
        assertThat(browser.getAttribute(SessionKeys.LOGIN_METHOD)).isEqualTo("passkey");
    }

    @Test
    void aDeletedUserCannotLogIn() throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        MockHttpSession browser = new MockHttpSession();
        String options = startLogin(browser);
        users.deleteById(user.getId());

        finishLogin(browser, device.login(options)).andExpect(status().isUnauthorized());
    }

    @Test
    void aLoginAnswerCannotBeReplayed() throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        MockHttpSession browser = new MockHttpSession();
        String answer = device.login(startLogin(browser));
        String ceremonyId = (String) browser.getAttribute(SessionKeys.PASSKEY_LOGIN);
        finishLogin(browser, answer).andExpect(status().isOk());

        // Someone who captured the answer and the ceremony id tries it again: the challenge is gone from Redis.
        MockHttpSession attacker = new MockHttpSession();
        attacker.setAttribute(SessionKeys.PASSKEY_LOGIN, ceremonyId);
        finishLogin(attacker, answer).andExpect(status().isUnauthorized());
        assertThat(attacker.getAttribute(SessionKeys.USER_ID)).isNull();
        assertThat(redis.hasKey(PasskeyService.LOGIN_PREFIX + ceremonyId)).isFalse();
    }

    @Test
    void anAnswerToAnotherChallengeIsRefused() throws Exception {
        SoftwareAuthenticator device = registeredDevice();
        MockHttpSession browser = new MockHttpSession();
        String oldAnswer = device.login(startLogin(browser));
        startLogin(browser);

        finishLogin(browser, oldAnswer).andExpect(status().isUnauthorized());
    }

    @Test
    void tooManyFailuresBlockTheIpAddress() throws Exception {
        SoftwareAuthenticator stranger = new SoftwareAuthenticator();
        stranger.register(fakeOptions());
        for (int i = 0; i < 20; i++) {
            refusedLogin(stranger);
        }

        mvc.perform(post("/api/auth/passkey/login/start").with(csrf()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"));
        finishLogin(new MockHttpSession(), "{}").andExpect(status().isTooManyRequests());
    }

    @Test
    void loginNeedsTheCsrfToken() throws Exception {
        mvc.perform(post("/api/auth/passkey/login/start")).andExpect(status().isForbidden());
    }

    // Helpers

    private SoftwareAuthenticator registeredDevice() throws Exception {
        SoftwareAuthenticator device = new SoftwareAuthenticator();
        register(session(user), device, null).andExpect(status().isCreated());
        return device;
    }

    /** Logs in with the device in a fresh browser and expects the one refusal answer; returns its body. */
    private String refusedLogin(SoftwareAuthenticator device) throws Exception {
        MockHttpSession browser = new MockHttpSession();
        return finishLogin(browser, device.login(startLogin(browser)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("passkey_failed"))
                .andExpect(jsonPath("$.detail").value(PasskeyLoginController.PASSKEY_FAILED))
                .andReturn().getResponse().getContentAsString();
    }

    private String startRegistration(MockHttpSession session) throws Exception {
        return mvc.perform(post("/api/auth/passkey/register/start").session(session).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private ResultActions register(MockHttpSession session, SoftwareAuthenticator device, String name)
            throws Exception {
        return finishRegistration(session, device.register(startRegistration(session)), name);
    }

    private ResultActions finishRegistration(MockHttpSession session, String credential, String name)
            throws Exception {
        ObjectNode body = JSON.createObjectNode();
        body.set("credential", JSON.readTree(credential));
        if (name != null) {
            body.put("name", name);
        }
        return mvc.perform(post("/api/auth/passkey/register/finish").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body.toString()));
    }

    private String startLogin(MockHttpSession browser) throws Exception {
        return mvc.perform(post("/api/auth/passkey/login/start").session(browser).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private ResultActions finishLogin(MockHttpSession browser, String credential) throws Exception {
        ObjectNode body = JSON.createObjectNode();
        body.set("credential", JSON.readTree(credential));
        return mvc.perform(post("/api/auth/passkey/login/finish").session(browser).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body.toString()));
    }

    /** Options for a device that is never registered here (the challenge does not matter). */
    private String fakeOptions() {
        return "{\"challenge\":\"" + SoftwareAuthenticator.base64Url(SoftwareAuthenticator.random(32))
                + "\",\"user\":{\"id\":\"" + SoftwareAuthenticator.base64Url(UserHandles.of(user.getId()).getBytes())
                + "\"}}";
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
