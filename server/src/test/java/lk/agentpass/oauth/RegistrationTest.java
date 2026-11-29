package lk.agentpass.oauth;

import static lk.agentpass.delegation.AgentFixture.loggedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Apps that register themselves (RFC 7591, FR-14, Day 37), then log a user in like any other app.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class RegistrationTest {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String NATIVE_CALLBACK = "http://127.0.0.1:9999/callback";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private JdbcTemplate jdbc;

    private final String ip = newAddress();

    @Test
    void aSelfRegisteredMcpClientLogsAUserInFromAnyLoopbackPort() throws Exception {
        String body = register("""
                {"client_name": "Desktop MCP client", "redirect_uris": ["%s"], "application_type": "native",
                 "token_endpoint_auth_method": "none", "scope": "openid email doctors:read",
                 "logo_uri": "https://ignored.example/logo.png"}""".formatted(NATIVE_CALLBACK))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.client_secret").doesNotExist())
                .andExpect(jsonPath("$.token_endpoint_auth_method").value("none"))
                .andExpect(jsonPath("$.grant_types[0]").value("authorization_code"))
                .andExpect(jsonPath("$.response_types[0]").value("code"))
                .andExpect(jsonPath("$.scope").value("openid email doctors:read"))
                .andExpect(jsonPath("$.redirect_uris[0]").value(NATIVE_CALLBACK))
                .andReturn().getResponse().getContentAsString();
        String clientId = JsonPath.read(body, "$.client_id");
        assertThat(clientId).matches("dyn-[a-z2-7]{20}");
        assertThat(JsonPath.<Integer>read(body, "$.client_id_issued_at").longValue())
                .isCloseTo(Instant.now().getEpochSecond(), offset(60L));
        Map<String, Object> row = jdbc.queryForMap("select type, dynamic, require_pkce, registered_ip, secret_hash"
                + " from clients where id = ?", clientId);
        assertThat(row).containsEntry("type", "public").containsEntry("dynamic", true)
                .containsEntry("require_pkce", true).containsEntry("registered_ip", ip);
        assertThat(row.get("secret_hash")).isNull();

        // A user logs in through it; the app listens on another port this time (RFC 8252).
        User kasun = newUser();
        MockHttpSession session = loggedIn(kasun);
        String callback = "http://127.0.0.1:51234/callback";
        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(32));
        String location = mvc.perform(get("/authorize").session(session)
                        .queryParam("response_type", "code")
                        .queryParam("client_id", clientId)
                        .queryParam("redirect_uri", callback)
                        .queryParam("scope", "openid email")
                        .queryParam("state", "st-1")
                        .queryParam("code_challenge", challenge(verifier))
                        .queryParam("code_challenge_method", "S256"))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).isEqualTo("/consent");
        String consent = mvc.perform(get("/api/consent").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clientName").value("Desktop MCP client"))
                .andExpect(jsonPath("$.dynamic").value(true))
                .andExpect(jsonPath("$.returnHost").value("127.0.0.1:51234"))
                .andReturn().getResponse().getContentAsString();
        String redirect = JsonPath.read(mvc.perform(post("/api/consent").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + JsonPath.read(consent, "$.requestId")
                                + "\",\"decision\":\"allow\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.redirect");
        assertThat(redirect).startsWith(callback + "?");
        String code = UriComponentsBuilder.fromUriString(redirect).build().getQueryParams().getFirst("code");

        mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "authorization_code")
                        .formField("client_id", clientId)
                        .formField("code", code)
                        .formField("redirect_uri", callback)
                        .formField("code_verifier", verifier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").isString())
                .andExpect(jsonPath("$.id_token").isString())
                .andExpect(jsonPath("$.scope").value("openid email"));

        // Without PKCE it cannot even start.
        mvc.perform(get("/authorize").session(session)
                        .queryParam("response_type", "code").queryParam("client_id", clientId)
                        .queryParam("redirect_uri", callback).queryParam("scope", "openid").queryParam("state", "s"))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION,
                        containsString("error=invalid_request")));
    }

    @Test
    void aConfidentialRegistrationGetsItsSecretOnceAndOnlyTheHashIsKept() throws Exception {
        String body = register("""
                {"client_name": "Clinic portal", "redirect_uris": ["https://portal.example.com/cb"],
                 "token_endpoint_auth_method": "client_secret_basic",
                 "grant_types": ["authorization_code", "refresh_token"]}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.client_secret_expires_at").value(0))
                .andExpect(jsonPath("$.scope").value("openid"))
                .andExpect(jsonPath("$.application_type").value("web"))
                .andReturn().getResponse().getContentAsString();
        String clientId = JsonPath.read(body, "$.client_id");
        String secret = JsonPath.read(body, "$.client_secret");

        assertThat(secret).matches("[A-Za-z0-9_-]{43}");
        assertThat(jdbc.queryForObject("select secret_hash from clients where id = ?", String.class, clientId))
                .isEqualTo(ClientSecrets.hash(secret));
        // The secret works (the code is wrong, not the client) ...
        token(clientId, secret, "authorization_code").andExpect(jsonPath("$.error").value("invalid_request"));
        token(clientId, "wrong", "authorization_code").andExpect(status().isUnauthorized());
        // ... but a self-registered app is never a machine identity.
        token(clientId, secret, "client_credentials").andExpect(jsonPath("$.error").value("unauthorized_client"));
        String log = String.join("\n", jdbc.queryForList("select details::text from audit_events where client_id = ?"
                + " and event_type = 'client.registered'", String.class, clientId));
        assertThat(log).contains("Clinic portal").contains("client_secret_basic").doesNotContain(secret)
                .doesNotContain(ClientSecrets.hash(secret));
    }

    @Test
    void eachBadRegistrationSaysWhatIsWrong() throws Exception {
        refused("""
                {"client_name": "Evil", "redirect_uris": ["http://evil.com/cb"]}""",
                "invalid_redirect_uri", "https");
        refused("""
                {"client_name": "Web", "redirect_uris": ["http://localhost:3000/cb"]}""",
                "invalid_redirect_uri", "application_type native");
        refused("""
                {"client_name": "Wild", "redirect_uris": ["https://*.example.com/cb"]}""",
                "invalid_redirect_uri", "wildcards");
        refused("""
                {"client_name": "Payer", "redirect_uris": ["https://pay.example.com/cb"],
                 "scope": "openid payments:write records:read"}""",
                "invalid_client_metadata", "Not available to self-registered apps: payments:write records:read");
        refused("""
                {"client_name": "Robot", "redirect_uris": ["https://bot.example.com/cb"],
                 "grant_types": ["client_credentials"]}""",
                "invalid_client_metadata", "grant_types");
        refused("""
                {"client_name": "Agent", "redirect_uris": ["https://bot.example.com/cb"],
                 "grant_types": ["authorization_code", "urn:openid:params:grant-type:ciba"]}""",
                "invalid_client_metadata", "grant_types");
        refused("""
                {"client_name": "<b>Google</b>", "redirect_uris": ["https://g.example.com/cb"]}""",
                "invalid_client_metadata", "client_name");
        refused("""
                {"redirect_uris": ["https://g.example.com/cb"]}""",
                "invalid_client_metadata", "client_name is required");
        refused("""
                {"client_name": "Keys", "redirect_uris": ["https://k.example.com/cb"],
                 "jwks_uri": "https://k.example.com/jwks"}""",
                "invalid_client_metadata", "jwks_uri is not supported");
        refused("""
                {"client_name": "Typed", "redirect_uris": "https://t.example.com/cb"}""",
                "invalid_client_metadata", "redirect_uris must be an array");
        refused("""
                {"client_name": "Auth", "redirect_uris": ["https://a.example.com/cb"],
                 "token_endpoint_auth_method": "private_key_jwt"}""",
                "invalid_client_metadata", "token_endpoint_auth_method");
        refused("not json", "invalid_client_metadata", "not valid JSON");
        assertThat(jdbc.queryForObject("select count(*) from clients where dynamic and name in ('Evil', 'Web',"
                + " 'Wild', 'Payer', 'Robot', 'Agent', 'Keys', 'Typed', 'Auth')", Long.class)).isZero();
    }

    @Test
    void oneAddressMayAskTenTimesAnHour() throws Exception {
        for (int i = 0; i < RegistrationController.MAX_PER_HOUR; i++) {
            register("{\"client_name\":\"App " + i + "\",\"redirect_uris\":[\"" + NATIVE_CALLBACK
                    + "\"],\"application_type\":\"native\"}").andExpect(status().isCreated());
        }
        register("{\"client_name\":\"One more\",\"redirect_uris\":[\"" + NATIVE_CALLBACK + "\"]}")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("rate_limited"));
    }

    @Test
    void discoveryNamesTheEndpoint() throws Exception {
        for (String document : List.of("/.well-known/openid-configuration",
                "/.well-known/oauth-authorization-server")) {
            mvc.perform(get(document)).andExpect(jsonPath("$.registration_endpoint")
                    .value(endsWith("/register")));
        }
    }

    @Test
    void adminsSeeSelfRegisteredAppsAndCanDeleteThem() throws Exception {
        // Confidential, so the only reason it cannot drop PKCE is that it registered itself.
        String clientId = JsonPath.read(register("""
                {"client_name": "Suspicious", "redirect_uris": ["https://sus.example.com/cb"],
                 "token_endpoint_auth_method": "client_secret_post"}""")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.client_id");
        User admin = newUser();
        jdbc.update("update users set is_admin = true where id = ?", admin.getId());
        MockHttpSession adminSession = loggedIn(admin);
        adminSession.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");

        String apps = mvc.perform(get("/admin/api/clients").session(adminSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Boolean>>read(apps, "$[?(@.id == '" + clientId + "')].dynamic"))
                .containsExactly(true);
        assertThat(JsonPath.<List<String>>read(apps, "$[?(@.id == '" + clientId + "')].registeredIp"))
                .containsExactly(ip);
        mvc.perform(put(adminSession, clientId, false)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.requirePkce").value("A self-registered app always needs PKCE"));

        mvc.perform(delete("/admin/api/clients/" + clientId).session(adminSession).with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("select count(*) from clients where id = ?", Long.class, clientId)).isZero();
    }

    // Helpers

    private ResultActions register(String json) throws Exception {
        return register(json, ip);
    }

    private ResultActions register(String json, String address) throws Exception {
        return mvc.perform(post("/register").contentType(MediaType.APPLICATION_JSON).content(json)
                .with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                }));
    }

    /** Each refusal from its own address, so the hourly limit never answers instead of the rule being tested. */
    private void refused(String json, String error, String description) throws Exception {
        register(json, newAddress())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.error_description").value(containsString(description)));
    }

    private ResultActions token(String clientId, String secret, String grant) throws Exception {
        return mvc.perform(post("/token").with(httpBasic(clientId, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", grant));
    }

    private static RequestBuilder put(MockHttpSession session, String id, boolean requirePkce) {
        return MockMvcRequestBuilders.put("/admin/api/clients/" + id)
                .session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Suspicious\",\"redirectUris\":[\"https://sus.example.com/cb\"],"
                        + "\"allowedScopes\":[\"openid\"],\"grantTypes\":[\"authorization_code\"],"
                        + "\"requirePkce\":" + requirePkce + "}");
    }

    private static String newAddress() {
        return "10." + RANDOM.nextInt(256) + "." + RANDOM.nextInt(256) + "." + RANDOM.nextInt(256);
    }

    private User newUser() {
        return signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
    }

    private static byte[] bytes(int length) {
        byte[] value = new byte[length];
        RANDOM.nextBytes(value);
        return value;
    }

    private static String challenge(String verifier) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }
}
