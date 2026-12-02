package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.oauth.AuthorizationCodeStore.UsedCode;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * A login code that comes back after it was used (RFC 6749, Section 4.1.2): two parties hold it, so everything the
 * first use produced is stopped, and the attempt is a blocked row in the audit log.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class AuthorizationCodeReuseTest {

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String SECRET = "secret";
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
    private AuthorizationCodeStore codes;

    @Autowired
    private JdbcTemplate jdbc;

    private User user;
    private MockHttpSession session;
    private String clientId;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        clientId = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "App", ClientSecrets.hash(SECRET), List.of(CALLBACK), SCOPES,
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN)));
        consents.grant(user.getId(), clientId, SCOPES);
    }

    @Test
    void aCodeUsedTwiceStopsEverythingTheFirstUseGot() throws Exception {
        String verifier = verifier();
        String code = code(verifier);
        Map<String, Object> first = JsonPath.read(exchange(code, verifier).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$");
        String accessToken = (String) first.get("access_token");
        String refreshToken = (String) first.get("refresh_token");
        userInfo(accessToken).andExpect(status().isOk());

        // Someone else (a thief, or the app replaying) shows the same code again.
        exchange(code, verifier)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"))
                .andExpect(jsonPath("$.error_description").value(TokenController.INVALID_CODE));

        userInfo(accessToken).andExpect(status().isUnauthorized());
        mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "refresh_token").formField("refresh_token", refreshToken)
                        .with(httpBasic(clientId, SECRET)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
        assertThat(reuseRows()).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("result", "blocked").containsEntry("user_id", user.getId());
            assertThat((String) row.get("details")).contains("family_id");
        });

        // A third try changes nothing more and is not written twice.
        exchange(code, verifier).andExpect(status().isBadRequest());
        assertThat(reuseRows()).hasSize(1);
    }

    @Test
    void aCodeThatWasNeverIssuedTriggersNothing() throws Exception {
        exchange("never-issued-" + UUID.randomUUID(), verifier())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));

        assertThat(reuseRows()).isEmpty();
    }

    @Test
    void aReuseWhileTheFirstUseIsStillAnsweringRevokesWhatThatUseIssues() throws Exception {
        String code = code(verifier());

        // The first request has taken the code and is still signing its tokens ...
        assertThat(codes.consume(code)).isPresent();
        // ... when the same code arrives again: nothing was issued yet, but the code is now known to be reused.
        Optional<UsedCode> reuse = codes.reuse(code);
        assertThat(reuse).hasValueSatisfying(used -> {
            assertThat(used.userId()).isEqualTo(user.getId());
            assertThat(used.clientId()).isEqualTo(clientId);
            assertThat(used.jti()).isNull();
            assertThat(used.firstReport()).isTrue();
        });

        // So the first request must not hand out what it just issued.
        assertThat(codes.recordIssued(code, UUID.randomUUID(), UUID.randomUUID().toString(),
                Instant.now().plusSeconds(900))).isFalse();
        assertThat(codes.reuse(code)).hasValueSatisfying(used -> assertThat(used.firstReport()).isFalse());
    }

    @Test
    void aCodeUsedOnceRecordsWhatItProducedForLater() throws Exception {
        String code = code(verifier());
        assertThat(codes.consume(code)).isPresent();
        UUID family = UUID.randomUUID();
        String jti = UUID.randomUUID().toString();
        Instant expiresAt = Instant.now().plusSeconds(900).truncatedTo(ChronoUnit.SECONDS);

        assertThat(codes.recordIssued(code, family, jti, expiresAt)).isTrue();

        assertThat(codes.reuse(code)).hasValueSatisfying(used -> {
            assertThat(used.familyId()).isEqualTo(family);
            assertThat(used.jti()).isEqualTo(jti);
            assertThat(used.expiresAt()).isEqualTo(expiresAt);
        });
    }

    private List<Map<String, Object>> reuseRows() {
        return jdbc.queryForList("select result, user_id, details::text as details from audit_events"
                + " where event_type = 'authorization_code.reuse_detected' and client_id = ?", clientId);
    }

    private ResultActions exchange(String code, String verifier) throws Exception {
        return mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .formField("code_verifier", verifier)
                .with(httpBasic(clientId, SECRET)));
    }

    private ResultActions userInfo(String accessToken) throws Exception {
        return mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    /** A real code from /authorize for this app and verifier. */
    private String code(String verifier) throws Exception {
        String location = mvc.perform(get("/authorize").session(session)
                        .queryParam("response_type", "code")
                        .queryParam("client_id", clientId)
                        .queryParam("redirect_uri", CALLBACK)
                        .queryParam("scope", String.join(" ", SCOPES))
                        .queryParam("state", "xyz")
                        .queryParam("code_challenge", challenge(verifier))
                        .queryParam("code_challenge_method", "S256"))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        return UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
    }

    private static String verifier() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }
}
