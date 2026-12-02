package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Refresh tokens through the real {@code /token} endpoint (FR-05, Days 11–12): rotation, the chain in the
 * database, and reuse detection (security checklist: a reused refresh token revokes the whole family).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class RefreshTokenTest {

    private static final String CALLBACK = "http://localhost:3000/callback";
    private static final String SECRET = "secret";
    private static final List<String> SCOPES = List.of("openid", "email", "doctors:read");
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
    private RefreshTokenRepository rows;

    private User user;
    private Instant authTime;
    private MockHttpSession session;
    private String clientId;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        authTime = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, authTime);
        clientId = confidentialApp(List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN));
    }

    // Day 11

    @Test
    void loginGivesARefreshTokenStoredOnlyAsAHash() throws Exception {
        Map<String, Object> answer = login();

        String refreshToken = (String) answer.get("refresh_token");
        assertThat(refreshToken).matches("[A-Za-z0-9_-]{43}");
        RefreshToken row = rowOf(refreshToken);
        assertThat(row.getTokenHash()).matches("[0-9a-f]{64}");
        assertThat(rows.findAll()).noneMatch(r -> r.getTokenHash().equals(refreshToken))
                .noneMatch(r -> r.toString().contains(refreshToken));
        assertThat(row.getUserId()).isEqualTo(user.getId());
        assertThat(row.getClientId()).isEqualTo(clientId);
        assertThat(row.getScopes()).isEqualTo(SCOPES);
        assertThat(row.getAuthTime()).isEqualTo(authTime);
        assertThat(row.getParentId()).isNull();
        assertThat(row.getUsedAt()).isNull();
        assertThat(Duration.between(Instant.now(), row.getExpiresAt())).isCloseTo(Duration.ofDays(30),
                Duration.ofMinutes(1));
    }

    @Test
    void refreshingThreeTimesGivesAChainOfNewTokens() throws Exception {
        Map<String, Object> first = login();
        String refreshToken = (String) first.get("refresh_token");
        UUID familyId = rowOf(refreshToken).getFamilyId();
        List<String> refreshTokens = new ArrayList<>(List.of(refreshToken));
        List<String> accessTokens = new ArrayList<>(List.of((String) first.get("access_token")));

        for (int i = 0; i < 3; i++) {
            Map<String, Object> answer = refresh(refreshTokens.getLast(), null)
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.token_type").value("Bearer"))
                    .andExpect(jsonPath("$.scope").value(String.join(" ", SCOPES)))
                    .andExpect(jsonPath("$.id_token").doesNotExist())
                    .andReturn().getResponse().getContentAsString()
                    .transform(body -> JsonPath.read(body, "$"));
            refreshTokens.add((String) answer.get("refresh_token"));
            accessTokens.add((String) answer.get("access_token"));
        }

        assertThat(refreshTokens).doesNotHaveDuplicates().hasSize(4);
        assertThat(accessTokens).doesNotHaveDuplicates().hasSize(4);
        for (String accessToken : accessTokens) {
            SignedJWT jwt = SignedJWT.parse(accessToken);
            assertThat(jwt.verify(new ECDSAVerifier(publishedKey(jwt.getHeader().getKeyID())))).isTrue();
            assertThat(jwt.getJWTClaimsSet().getLongClaim("auth_time")).isEqualTo(authTime.getEpochSecond());
            assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo(user.getId().toString());
        }

        List<RefreshToken> chain = rows.findByFamilyIdOrderByCreatedAt(familyId);
        assertThat(chain).hasSize(4);
        assertThat(chain.getFirst().getParentId()).isNull();
        for (int i = 1; i < chain.size(); i++) {
            assertThat(chain.get(i).getParentId()).isEqualTo(chain.get(i - 1).getId());
            assertThat(chain.get(i).getFamilyId()).isEqualTo(familyId);
            assertThat(chain.get(i).getExpiresAt()).as("absolute lifetime")
                    .isEqualTo(chain.getFirst().getExpiresAt());
            assertThat(chain.get(i - 1).getUsedAt()).isNotNull();
        }
        assertThat(chain.getLast().getUsedAt()).isNull();
        assertThat(chain).allMatch(row -> row.getRevokedAt() == null);
    }

    @Test
    void scopeCanBeNarrowedForTheAccessTokenOnly() throws Exception {
        String refreshToken = (String) login().get("refresh_token");

        String body = refresh(refreshToken, "doctors:read")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("doctors:read"))
                .andReturn().getResponse().getContentAsString();

        SignedJWT jwt = SignedJWT.parse(JsonPath.read(body, "$.access_token"));
        assertThat(jwt.getJWTClaimsSet().getStringClaim("scope")).isEqualTo("doctors:read");
        assertThat(rowOf(JsonPath.read(body, "$.refresh_token")).getScopes()).isEqualTo(SCOPES);
    }

    @Test
    void scopeCannotBeWidened() throws Exception {
        String refreshToken = (String) login().get("refresh_token");

        // RFC 6749, Section 6: asking for a scope the token never had is invalid_scope.
        refresh(refreshToken, "openid payments:write")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_scope"));
    }

    // Day 21: an admin's change to the app counts at the next refresh

    @Test
    void aScopeTheAdminRemovedIsGoneAtTheNextRefresh() throws Exception {
        String refreshToken = (String) login().get("refresh_token");
        changeApp(List.of("openid", "doctors:read"), List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN));

        String body = refresh(refreshToken, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("openid doctors:read"))
                .andReturn().getResponse().getContentAsString();
        assertThat(rowOf(JsonPath.read(body, "$.refresh_token")).getScopes()).containsExactly("openid", "doctors:read");

        changeApp(SCOPES, List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN));
        refresh(JsonPath.read(body, "$.refresh_token"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("openid doctors:read"));
    }

    @Test
    void whenTheAdminRemovedEveryScopeOfTheTokenRefreshIsRefused() throws Exception {
        String refreshToken = (String) login().get("refresh_token");
        changeApp(List.of("profile"), List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN));

        refused(refreshRequest(refreshToken, null).with(httpBasic(clientId, SECRET)));
        assertThat(rowOf(refreshToken).getRevokedAt()).as("the family is ended").isNotNull();
    }

    @Test
    void removingTheRefreshGrantStopsRefreshAtOnce() throws Exception {
        String refreshToken = (String) login().get("refresh_token");
        changeApp(SCOPES, List.of(GrantTypes.AUTHORIZATION_CODE));

        refused(refreshRequest(refreshToken, null).with(httpBasic(clientId, SECRET)), "unauthorized_client");
    }

    @Test
    void anotherClientCannotUseTheToken() throws Exception {
        String refreshToken = (String) login().get("refresh_token");
        String other = confidentialApp(List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN));

        refused(refreshRequest(refreshToken, null).with(httpBasic(other, SECRET)));
        // Untouched: the real client can still use it.
        refresh(refreshToken, null).andExpect(status().isOk());
    }

    @Test
    void unknownTokenIsRefused() throws Exception {
        refused(refreshRequest("no-such-token", null).with(httpBasic(clientId, SECRET)));
    }

    @Test
    void expiredTokenIsRefused() throws Exception {
        String plain = "expired-token";
        rows.save(RefreshToken.firstOfFamily(ClientSecrets.hash(plain), user.getId(), clientId, SCOPES, authTime,
                Instant.now().minus(Duration.ofDays(31)), Instant.now().minus(Duration.ofDays(1))));

        refused(refreshRequest(plain, null).with(httpBasic(clientId, SECRET)));
    }

    @Test
    void clientWithoutTheRefreshGrantGetsNoRefreshToken() throws Exception {
        clientId = confidentialApp(List.of(GrantTypes.AUTHORIZATION_CODE));

        Map<String, Object> answer = login();

        assertThat(answer).containsKey("access_token").doesNotContainKey("refresh_token");
        refused(refreshRequest("anything", null).with(httpBasic(clientId, SECRET)), "unauthorized_client");
    }

    @Test
    void publicClientRefreshesWithItsClientIdOnly() throws Exception {
        clientId = "spa-" + UUID.randomUUID();
        clients.save(Client.publicClient(clientId, "SPA", List.of(CALLBACK), SCOPES,
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN)));
        String refreshToken = (String) login().get("refresh_token");

        mvc.perform(refreshRequest(refreshToken, null).formField("client_id", clientId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refresh_token").isNotEmpty());
    }

    @Test
    void missingRefreshTokenIsInvalidRequest() throws Exception {
        mvc.perform(post("/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "refresh_token").with(httpBasic(clientId, SECRET)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
    }

    // Day 12

    @Test
    void aReusedTokenRevokesTheWholeFamily(CapturedOutput output) throws Exception {
        String tokenA = (String) login().get("refresh_token");
        UUID familyId = rowOf(tokenA).getFamilyId();
        String otherFamily = (String) login().get("refresh_token");

        String tokenB = JsonPath.read(refresh(tokenA, null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.refresh_token");

        // A is used up: showing it again means someone else has it.
        refused(refreshRequest(tokenA, null).with(httpBasic(clientId, SECRET)));
        // The revocation was committed although the answer was an error.
        assertThat(rows.findByFamilyIdOrderByCreatedAt(familyId)).hasSize(2)
                .allMatch(row -> row.getRevokedAt() != null);
        // So B, the token the real user (or the thief) holds now, is dead too.
        refused(refreshRequest(tokenB, null).with(httpBasic(clientId, SECRET)));
        assertThat(output).contains("Refresh token reuse detected, family " + familyId + " of client " + clientId)
                .doesNotContain(tokenA).doesNotContain(tokenB);

        // Another login of the same user is not affected.
        assertThat(rowOf(otherFamily).getRevokedAt()).isNull();
        refresh(otherFamily, null).andExpect(status().isOk());
    }

    @Test
    void aReusedTokenAlsoStopsTheAccessTokensOfItsFamilyAtOnce() throws Exception {
        Map<String, Object> first = login();
        String accessAtLogin = (String) first.get("access_token");
        String tokenA = (String) first.get("refresh_token");
        String body = refresh(tokenA, null).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String accessAfterRefresh = JsonPath.read(body, "$.access_token");
        String otherLogin = (String) login().get("access_token");
        // Each row remembers the access token issued with it (V12).
        assertThat(rowOf(tokenA).getAccessTokenJti())
                .isEqualTo(SignedJWT.parse(accessAtLogin).getJWTClaimsSet().getJWTID());
        userInfo(accessAtLogin).andExpect(status().isOk());
        userInfo(accessAfterRefresh).andExpect(status().isOk());

        refused(refreshRequest(tokenA, null).with(httpBasic(clientId, SECRET)));

        // Not 15 minutes later: now.
        userInfo(accessAtLogin).andExpect(status().isUnauthorized());
        userInfo(accessAfterRefresh).andExpect(status().isUnauthorized());
        userInfo(otherLogin).andExpect(status().isOk());
    }

    @Test
    void aRevokedTokenIsRefusedWithoutANewRevocation(CapturedOutput output) throws Exception {
        String tokenA = (String) login().get("refresh_token");
        UUID familyId = rowOf(tokenA).getFamilyId();
        String tokenB = JsonPath.read(refresh(tokenA, null).andReturn().getResponse().getContentAsString(),
                "$.refresh_token");
        refused(refreshRequest(tokenA, null).with(httpBasic(clientId, SECRET)));
        List<Instant> revokedAt = rows.findByFamilyIdOrderByCreatedAt(familyId).stream()
                .map(RefreshToken::getRevokedAt).toList();
        int warningsBefore = countReuseWarnings(output);

        refused(refreshRequest(tokenB, null).with(httpBasic(clientId, SECRET)));

        assertThat(rows.findByFamilyIdOrderByCreatedAt(familyId).stream().map(RefreshToken::getRevokedAt))
                .as("revoked_at stays as it was").containsExactlyElementsOf(revokedAt);
        assertThat(countReuseWarnings(output)).isEqualTo(warningsBefore);
    }

    @Test
    void twoRequestsWithTheSameTokenAtOnceLetOnlyOneThrough() throws Exception {
        String token = (String) login().get("refresh_token");
        UUID familyId = rowOf(token).getFamilyId();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> results = List.of(
                    executor.submit(() -> statusAfter(start, token)),
                    executor.submit(() -> statusAfter(start, token)));
            start.countDown();
            List<Integer> statuses = List.of(results.get(0).get(), results.get(1).get());

            assertThat(statuses).containsExactlyInAnyOrder(200, 400);
        } finally {
            executor.shutdownNow();
        }
        // Strict rotation: the duplicate counts as reuse, so the family (including the new token) is revoked.
        assertThat(rows.findByFamilyIdOrderByCreatedAt(familyId)).hasSize(2)
                .allMatch(row -> row.getRevokedAt() != null);
    }

    // Helpers

    private int statusAfter(CountDownLatch start, String token) throws Exception {
        start.await();
        return mvc.perform(refreshRequest(token, null).with(httpBasic(clientId, SECRET)))
                .andReturn().getResponse().getStatus();
    }

    private static int countReuseWarnings(CapturedOutput output) {
        return output.toString().split("Refresh token reuse detected", -1).length - 1;
    }

    private String confidentialApp(List<String> grantTypes) {
        String id = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(id, "App", ClientSecrets.hash(SECRET), List.of(CALLBACK), SCOPES,
                grantTypes));
        return id;
    }

    /** What an admin does in the console: new scopes and grant types for the app. */
    private void changeApp(List<String> scopes, List<String> grantTypes) {
        Client client = clients.findById(clientId).orElseThrow();
        client.update(client.getName(), client.getRedirectUris(), scopes, grantTypes, client.requiresPkce());
        clients.save(client);
    }

    /** /authorize (consent already given) → /token; returns the token answer. */
    private Map<String, Object> login() throws Exception {
        consents.grant(user.getId(), clientId, SCOPES);
        String verifier = verifier();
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
        String code = UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
        MockHttpServletRequestBuilder request = post("/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "authorization_code")
                .formField("code", code)
                .formField("redirect_uri", CALLBACK)
                .formField("code_verifier", verifier);
        Client client = clients.findById(clientId).orElseThrow();
        request = client.isConfidential() ? request.with(httpBasic(clientId, SECRET))
                : request.formField("client_id", clientId);
        String body = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$");
    }

    private ResultActions userInfo(String accessToken) throws Exception {
        return mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    private ResultActions refresh(String refreshToken, String scope) throws Exception {
        return mvc.perform(refreshRequest(refreshToken, scope).with(httpBasic(clientId, SECRET)));
    }

    private static MockHttpServletRequestBuilder refreshRequest(String refreshToken, String scope) {
        MockHttpServletRequestBuilder request = post("/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "refresh_token")
                .formField("refresh_token", refreshToken);
        if (scope != null) {
            request.formField("scope", scope);
        }
        return request;
    }

    private void refused(MockHttpServletRequestBuilder request) throws Exception {
        refused(request, "invalid_grant");
    }

    private void refused(MockHttpServletRequestBuilder request, String error) throws Exception {
        MvcResult result = mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.access_token").doesNotExist())
                .andExpect(jsonPath("$.refresh_token").doesNotExist())
                .andReturn();
        if ("invalid_grant".equals(error)) {
            assertThat(JsonPath.<String>read(result.getResponse().getContentAsString(), "$.error_description"))
                    .isEqualTo(TokenController.INVALID_REFRESH_TOKEN);
        }
    }

    /** The row of a plain token, without the row lock (which needs a transaction). */
    private RefreshToken rowOf(String plainToken) {
        String hash = ClientSecrets.hash(plainToken);
        return rows.findAll().stream().filter(row -> row.getTokenHash().equals(hash)).findFirst().orElseThrow();
    }

    private ECKey publishedKey(String kid) throws Exception {
        return (ECKey) JWKSet.parse(mvc.perform(get("/jwks.json")).andReturn().getResponse().getContentAsString())
                .getKeyByKeyId(kid);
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
