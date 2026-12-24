package lk.agentpass.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.totp.TotpService;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import lk.agentpass.oauth.AccessTokenVerifier;
import lk.agentpass.oauth.ClientSecrets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The admin API (FR-09, Day 19): who may use it, the users API and the apps API.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class AdminApiTest {

    private static final String PASSWORD = "correct horse battery";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private TotpService totp;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private AccessTokenVerifier verifier;

    private User admin;
    private MockHttpSession adminSession;

    @BeforeEach
    void setUp() {
        admin = newUser("admin");
        jdbc.update("update users set is_admin = true where id = ?", admin.getId());
        adminSession = session(admin, "passkey");
        Set<String> keys = redis.keys("*-fail:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    // The gate

    @Test
    void notLoggedInIs401() throws Exception {
        mvc.perform(get("/admin/api/users"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("not_logged_in"));
    }

    @Test
    void aNormalUserIs403() throws Exception {
        mvc.perform(get("/admin/api/users").session(session(newUser("user"), "passkey")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("forbidden"));
    }

    @Test
    void anAdminWithOnlyAPasswordLoginIsRefused() throws Exception {
        mvc.perform(get("/admin/api/users").session(session(admin, "password")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("strong_login_required"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"passkey", "password+totp"})
    void anAdminWithAStrongLoginGetsIn(String method) throws Exception {
        mvc.perform(get("/admin/api/users").session(session(admin, method))).andExpect(status().isOk());
    }

    @Test
    void takingAdminRightsAwayWorksAtOnce() throws Exception {
        mvc.perform(get("/admin/api/users").session(adminSession)).andExpect(status().isOk());
        jdbc.update("update users set is_admin = false where id = ?", admin.getId());

        mvc.perform(get("/admin/api/users").session(adminSession)).andExpect(status().isForbidden());
    }

    @Test
    void aDisabledAdminIsRefused() throws Exception {
        jdbc.update("update users set disabled = true where id = ?", admin.getId());

        mvc.perform(get("/admin/api/users").session(adminSession)).andExpect(status().isForbidden());
    }

    // Users

    @Test
    void meIsTheAdminUsingTheConsole() throws Exception {
        mvc.perform(get("/admin/api/me").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(admin.getId().toString()))
                .andExpect(jsonPath("$.admin").value(true));
    }

    @Test
    void theUserListNeverShowsPasswordHashes() throws Exception {
        User user = newUser("listed");

        String body = mvc.perform(get("/admin/api/users").session(adminSession).queryParam("search", user.getEmail()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].email").value(user.getEmail()))
                .andExpect(jsonPath("$.items[0].emailVerified").value(false))
                .andExpect(jsonPath("$.items[0].admin").value(false))
                .andExpect(jsonPath("$.items[0].totpEnabled").value(false))
                .andExpect(jsonPath("$.items[0].passkeyCount").value(0))
                .andExpect(jsonPath("$.total").value(1))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("password").doesNotContain("$argon2").doesNotContain("hash");
    }

    @Test
    void searchTreatsPercentAndUnderscoreAsPlainText() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        User exact = signupService.signup("a_b" + tag + "@example.com", PASSWORD);
        signupService.signup("axb" + tag + "@example.com", PASSWORD);

        mvc.perform(get("/admin/api/users").session(adminSession).queryParam("search", "A_B" + tag))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(exact.getId().toString()));
        mvc.perform(get("/admin/api/users").session(adminSession).queryParam("search", "%" + tag))
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void thePageSizeIsCapped() throws Exception {
        mvc.perform(get("/admin/api/users").session(adminSession).queryParam("size", "1000"))
                .andExpect(jsonPath("$.size").value(AdminUserService.MAX_PAGE_SIZE));
    }

    @Test
    void disablingEndsEveryWayIn() throws Exception {
        User user = newUser("victim");
        MockHttpSession openSession = session(user, "password");
        mvc.perform(get("/api/account").session(openSession)).andExpect(status().isOk());

        mvc.perform(post("/admin/api/users/" + user.getId() + "/disable").session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/account").session(openSession)).andExpect(status().isUnauthorized());
        login(user).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("invalid_credentials"));
        mvc.perform(get("/admin/api/users").session(adminSession).queryParam("search", user.getEmail()))
                .andExpect(jsonPath("$.items[0].disabled").value(true));

        mvc.perform(post("/admin/api/users/" + user.getId() + "/enable").session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());
        login(user).andExpect(status().isOk());
    }

    @Test
    void anAdminCannotRemoveTheirOwnAccess() throws Exception {
        mvc.perform(post("/admin/api/users/" + admin.getId() + "/disable").session(adminSession).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("self"));
        mvc.perform(delete("/admin/api/users/" + admin.getId()).session(adminSession).with(csrf()))
                .andExpect(status().isConflict());
    }

    @Test
    void anotherAdminCanBeDisabledWhileOneStaysActive() throws Exception {
        User other = newUser("admin2");
        jdbc.update("update users set is_admin = true where id = ?", other.getId());

        mvc.perform(post("/admin/api/users/" + other.getId() + "/disable").session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());
    }

    @Test
    void twoAdminsRemovingEachOtherAtOnceLeaveOneAdmin() throws Exception {
        for (int round = 0; round < 10; round++) {
            jdbc.update("update users set is_admin = false");
            User one = newUser("admin-one");
            User two = newUser("admin-two");
            jdbc.update("update users set is_admin = true where id in (?, ?)", one.getId(), two.getId());
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                Future<Integer> first = pool.submit(() -> disableWhen(start, one, two));
                Future<Integer> second = pool.submit(() -> disableWhen(start, two, one));
                start.countDown();
                // The loser is refused as the last admin (409), or no longer an admin at all (401).
                assertThat(List.of(first.get(), second.get())).containsOnlyOnce(204);
            }
            assertThat(jdbc.queryForObject("select count(*) from users where is_admin and not disabled",
                    Integer.class)).as("active admins after round " + round).isEqualTo(1);
        }
    }

    private int disableWhen(CountDownLatch start, User actor, User target) throws Exception {
        MockHttpSession session = session(actor, "passkey");
        start.await();
        return mvc.perform(post("/admin/api/users/" + target.getId() + "/disable").session(session).with(csrf()))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void resetTotpTurnsOffAUsersTwoStepLogin() throws Exception {
        User user = newUser("lostphone");
        totp.enable(user.getId(), totp.newSecret(), 0);

        mvc.perform(delete("/admin/api/users/" + user.getId() + "/totp").session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(totp.isEnabled(user.getId())).isFalse();
    }

    @Test
    void deletingAUserRemovesTheAccount() throws Exception {
        User user = newUser("deleted");

        mvc.perform(delete("/admin/api/users/" + user.getId()).session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/admin/api/users/" + user.getId()).session(adminSession).with(csrf()))
                .andExpect(status().isNotFound());
        login(user).andExpect(status().isUnauthorized());
    }

    @Test
    void everyChangeNeedsTheCsrfToken() throws Exception {
        User user = newUser("csrf");

        mvc.perform(post("/admin/api/users/" + user.getId() + "/disable").session(adminSession))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/admin/api/users/" + user.getId()).session(adminSession)).andExpect(status().isForbidden());
        mvc.perform(post("/admin/api/clients").session(adminSession).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isForbidden());
        mvc.perform(put("/admin/api/clients/x").session(adminSession).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isForbidden());
    }

    // Apps

    @Test
    void aConfidentialAppGetsItsSecretOnceAndItWorks() throws Exception {
        String id = "machine-" + UUID.randomUUID().toString().substring(0, 8);
        String body = createClient(id, "confidential", List.of(), List.of("doctors:read"),
                List.of("client_credentials"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.client.id").value(id))
                .andExpect(jsonPath("$.client.type").value("confidential"))
                .andExpect(jsonPath("$.client.requirePkce").value(true))
                .andReturn().getResponse().getContentAsString();
        String secret = JsonPath.read(body, "$.clientSecret");
        assertThat(secret).matches("[A-Za-z0-9_-]{43}");

        String list = mvc.perform(get("/admin/api/clients").session(adminSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String one = mvc.perform(get("/admin/api/clients/" + id).session(adminSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        for (String answer : List.of(list, one)) {
            assertThat(answer).contains(id).doesNotContain(secret).doesNotContain(ClientSecrets.hash(secret))
                    .doesNotContain("secret");
        }

        machineToken(id, secret).andExpect(status().isOk());
    }

    @Test
    void rotatingTheSecretStopsTheOldOne() throws Exception {
        String id = "rotate-" + UUID.randomUUID().toString().substring(0, 8);
        String oldSecret = JsonPath.read(createClient(id, "confidential", List.of(), List.of("doctors:read"),
                List.of("client_credentials")).andReturn().getResponse().getContentAsString(), "$.clientSecret");

        String newSecret = JsonPath.read(mvc.perform(post("/admin/api/clients/" + id + "/secret")
                        .session(adminSession).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString(), "$.clientSecret");

        assertThat(newSecret).isNotEqualTo(oldSecret);
        machineToken(id, oldSecret).andExpect(status().isUnauthorized());
        machineToken(id, newSecret).andExpect(status().isOk());
    }

    @Test
    void anAppInUseSeesEveryAdminChangeAtOnce() throws Exception {
        // Day 53: apps are cached in memory (oauth.ClientCache). Each step uses the app first, so the cache holds
        // it, then changes it through the console: the change must count at once, never 30 seconds later.
        String id = "cached-" + UUID.randomUUID().toString().substring(0, 8);
        String oldSecret = JsonPath.read(createClient(id, "confidential", List.of(), List.of("doctors:read"),
                List.of("client_credentials")).andReturn().getResponse().getContentAsString(), "$.clientSecret");
        machineToken(id, oldSecret).andExpect(status().isOk());

        String newSecret = JsonPath.read(mvc.perform(post("/admin/api/clients/" + id + "/secret")
                        .session(adminSession).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clientSecret");
        machineToken(id, oldSecret).andExpect(status().isUnauthorized());
        String token = JsonPath.read(machineToken(id, newSecret).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.access_token");
        assertThat(verifier.verify(token)).isInstanceOf(Verified.class);

        mvc.perform(put("/admin/api/clients/" + id).session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clientJson(null, "Test app", null, List.of("https://app.example.com/callback"),
                                List.of("doctors:read"), List.of("authorization_code"))))
                .andExpect(status().isOk());
        machineToken(id, newSecret).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("unauthorized_client"));

        mvc.perform(delete("/admin/api/clients/" + id).session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());
        machineToken(id, newSecret).andExpect(status().isUnauthorized());
        assertThat(verifier.verify(token)).as("a deleted app's token stops at once").isInstanceOf(Rejected.class);
    }

    @Test
    void theFormOptionsComeFromTheServer() throws Exception {
        mvc.perform(get("/admin/api/clients/options").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scopes[0].name").value("openid"))
                .andExpect(jsonPath("$.scopes[0].description").isNotEmpty())
                .andExpect(jsonPath("$.scopes[0].userOnly").value(true))
                .andExpect(jsonPath("$.scopes[?(@.name == 'doctors:read')].userOnly").value(false))
                .andExpect(jsonPath("$.grantTypes").value(contains(
                        "authorization_code", "refresh_token", "client_credentials")));
        mvc.perform(get("/admin/api/clients/options")).andExpect(status().isUnauthorized());
    }

    @Test
    void optionsIsAReservedClientId() throws Exception {
        createClient("options", "confidential", List.of(), List.of("doctors:read"), List.of("client_credentials"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.id").exists());
    }

    @Test
    void aConfidentialAppMayTurnRequirePkceOffAndOnAgain() throws Exception {
        String id = "nopkce-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/admin/api/clients").session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(appJson(id, "confidential", false)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.client.requirePkce").value(false));
        mvc.perform(get("/admin/api/clients/" + id).session(adminSession))
                .andExpect(jsonPath("$.requirePkce").value(false));

        mvc.perform(put("/admin/api/clients/" + id).session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(appJson(null, null, true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requirePkce").value(true));
    }

    @Test
    void aPublicAppCannotTurnRequirePkceOff() throws Exception {
        String id = "spa-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/admin/api/clients").session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(appJson(id, "public", false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.requirePkce").exists());

        mvc.perform(post("/admin/api/clients").session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(appJson(id, "public", true)))
                .andExpect(status().isCreated());
        mvc.perform(put("/admin/api/clients/" + id).session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(appJson(null, null, false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.requirePkce").exists());
    }

    @Test
    void aPublicAppNeverGetsASecret() throws Exception {
        String id = "spa-" + UUID.randomUUID().toString().substring(0, 8);

        createClient(id, "public", List.of("https://spa.example.com/callback"), List.of("openid"),
                List.of("authorization_code", "refresh_token"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.clientSecret").doesNotExist());
        mvc.perform(post("/admin/api/clients/" + id + "/secret").session(adminSession).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("public_client"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://app.example.com/callback",
        "https://app.example.com/callback#token",
        "https://user:pw@app.example.com/callback",
        "https://*.example.com/callback",
        "/callback",
        "app.example.com/callback",
        "javascript:alert(1)"
    })
    void badRedirectUrisAreRefused(String uri) throws Exception {
        createClient("bad-" + UUID.randomUUID().toString().substring(0, 8), "confidential", List.of(uri),
                List.of("openid"), List.of("authorization_code"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors['redirectUris[0]']").exists());
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:3000/cb", "http://127.0.0.1:9000/cb", "https://app.example.com/cb"})
    void goodRedirectUrisAreAccepted(String uri) throws Exception {
        createClient("ok-" + UUID.randomUUID().toString().substring(0, 8), "confidential", List.of(uri),
                List.of("openid"), List.of("authorization_code")).andExpect(status().isCreated());
    }

    @Test
    void theRegistrationRulesAreChecked() throws Exception {
        String id = "rules-" + UUID.randomUUID().toString().substring(0, 8);
        List<String> cb = List.of("https://app.example.com/cb");

        createClient(id, "confidential", cb, List.of("unknown:scope"), List.of("authorization_code"))
                .andExpect(jsonPath("$.errors.allowedScopes").exists());
        createClient(id, "confidential", cb, List.of("openid"), List.of("password"))
                .andExpect(jsonPath("$.errors.grantTypes").exists());
        createClient(id, "confidential", List.of(), List.of("openid"), List.of("authorization_code"))
                .andExpect(jsonPath("$.errors.redirectUris").exists());
        createClient(id, "public", List.of(), List.of("doctors:read"), List.of("client_credentials"))
                .andExpect(jsonPath("$.errors.grantTypes").exists());
        createClient(id, "confidential", cb, List.of("openid"), List.of("refresh_token"))
                .andExpect(jsonPath("$.errors.grantTypes").exists());
        createClient(id, "robot", cb, List.of("openid"), List.of("authorization_code"))
                .andExpect(jsonPath("$.errors.type").exists());
        createClient("-bad", "confidential", cb, List.of("openid"), List.of("authorization_code"))
                .andExpect(jsonPath("$.errors.id").exists());
        createClient("AB", "confidential", cb, List.of("openid"), List.of("authorization_code"))
                .andExpect(jsonPath("$.errors.id").exists());

        createClient(id, "confidential", cb, List.of("openid"), List.of("authorization_code"))
                .andExpect(status().isCreated());
        createClient(id, "confidential", cb, List.of("openid"), List.of("authorization_code"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("client_exists"));
    }

    @Test
    void anAppCanBeChangedButNotItsType() throws Exception {
        String id = "edit-" + UUID.randomUUID().toString().substring(0, 8);
        createClient(id, "confidential", List.of("https://app.example.com/cb"), List.of("openid"),
                List.of("authorization_code"));

        mvc.perform(put("/admin/api/clients/" + id).session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clientJson(null, "Renamed", null, List.of("https://app.example.com/new"),
                                List.of("openid", "email"), List.of("authorization_code"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed"))
                .andExpect(jsonPath("$.redirectUris[0]").value("https://app.example.com/new"));
        mvc.perform(put("/admin/api/clients/" + id).session(adminSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clientJson(null, "X", "public", List.of("https://app.example.com/new"),
                                List.of("openid"), List.of("authorization_code"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.type").exists());
    }

    @Test
    void aDeletedAppStopsWorking() throws Exception {
        String id = "gone-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = JsonPath.read(createClient(id, "confidential", List.of(), List.of("doctors:read"),
                List.of("client_credentials")).andReturn().getResponse().getContentAsString(), "$.clientSecret");

        mvc.perform(delete("/admin/api/clients/" + id).session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());

        machineToken(id, secret).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/api/clients/" + id).session(adminSession)).andExpect(status().isNotFound());
    }

    // Helpers

    private User newUser(String prefix) {
        return signupService.signup(prefix + "-" + UUID.randomUUID() + "@example.com", PASSWORD);
    }

    private ResultActions login(User user) throws Exception {
        return mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"));
    }

    private ResultActions createClient(String id, String type, List<String> uris, List<String> scopes,
            List<String> grants) throws Exception {
        return mvc.perform(post("/admin/api/clients").session(adminSession).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(clientJson(id, "Test app", type, uris, scopes, grants)));
    }

    private ResultActions machineToken(String id, String secret) throws Exception {
        return mvc.perform(post("/token").with(httpBasic(id, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "client_credentials"));
    }

    private static String clientJson(String id, String name, String type, List<String> uris, List<String> scopes,
            List<String> grants) {
        return "{" + (id == null ? "" : "\"id\":\"" + id + "\",") + "\"name\":\"" + name + "\","
                + (type == null ? "" : "\"type\":\"" + type + "\",")
                + "\"redirectUris\":" + array(uris) + ",\"allowedScopes\":" + array(scopes)
                + ",\"grantTypes\":" + array(grants) + "}";
    }

    /** An app for the authorization code flow with "Require PKCE" set; id and type are left out when null. */
    private static String appJson(String id, String type, boolean requirePkce) {
        return "{" + (id == null ? "" : "\"id\":\"" + id + "\",") + (type == null ? "" : "\"type\":\"" + type + "\",")
                + "\"name\":\"PKCE app\",\"redirectUris\":[\"https://app.example.com/cb\"],"
                + "\"allowedScopes\":[\"openid\"],\"grantTypes\":[\"authorization_code\"],"
                + "\"requirePkce\":" + requirePkce + "}";
    }

    private static String array(List<String> values) {
        return values.stream().map(value -> "\"" + value + "\"").toList().toString().replace(", ", ",");
    }

    private static MockHttpSession session(User user, String loginMethod) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        session.setAttribute(SessionKeys.LOGIN_METHOD, loginMethod);
        return session;
    }
}
