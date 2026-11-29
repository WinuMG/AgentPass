package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Tokens for machines: {@code grant_type=client_credentials} (FR-06, Day 13).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ClientCredentialsTest {

    private static final String SECRET = "machine-secret";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private AccessTokenVerifier verifier;

    private String machine;

    @BeforeEach
    void registerMachineClient() {
        machine = machineClient(List.of("doctors:read", "appointments:read", "openid", "email"),
                List.of(GrantTypes.CLIENT_CREDENTIALS));
    }

    @Test
    void rightSecretGivesATokenForTheClientItself() throws Exception {
        String body = mvc.perform(request("doctors:read").with(httpBasic(machine, SECRET)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.expires_in").value(900))
                .andExpect(jsonPath("$.scope").value("doctors:read"))
                .andExpect(jsonPath("$.refresh_token").doesNotExist())
                .andExpect(jsonPath("$.id_token").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        String accessToken = JsonPath.read(body, "$.access_token");
        JWTClaimsSet claims = SignedJWT.parse(accessToken).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(machine);
        assertThat(claims.getStringClaim("client_id")).isEqualTo(machine);
        assertThat(claims.getAudience()).containsExactly(machine);
        assertThat(claims.getStringClaim("scope")).isEqualTo("doctors:read");
        assertThat(claims.getClaims()).doesNotContainKey("auth_time");
        assertThat(verifier.verify(accessToken)).isInstanceOfSatisfying(Verified.class,
                verified -> assertThat(verified.token().subject()).isEqualTo(machine));
    }

    @Test
    void formSecretWorksToo() throws Exception {
        mvc.perform(request("doctors:read").formField("client_id", machine).formField("client_secret", SECRET))
                .andExpect(status().isOk());
    }

    @Test
    void noScopeMeansEveryMachineScopeTheClientIsAllowed() throws Exception {
        mvc.perform(request(null).with(httpBasic(machine, SECRET)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("doctors:read appointments:read"));
    }

    @Test
    void scopeNotAllowedForTheClientIsRefused() throws Exception {
        refused(request("doctors:read payments:write").with(httpBasic(machine, SECRET)), 400, "invalid_scope");
    }

    @Test
    void userScopesAreNeverGivenToAMachine() throws Exception {
        refused(request("openid").with(httpBasic(machine, SECRET)), 400, "invalid_scope");
        refused(request("doctors:read email").with(httpBasic(machine, SECRET)), 400, "invalid_scope");
    }

    @Test
    void publicClientCannotUseIt() throws Exception {
        String spa = "spa-" + UUID.randomUUID();
        clients.save(Client.publicClient(spa, "SPA", List.of("http://localhost:3000/callback"),
                List.of("doctors:read"), List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.CLIENT_CREDENTIALS)));

        refused(request("doctors:read").formField("client_id", spa), 400, "unauthorized_client");
    }

    @Test
    void confidentialClientWithoutTheGrantIsRefused() throws Exception {
        String website = machineClient(List.of("doctors:read"), List.of(GrantTypes.AUTHORIZATION_CODE));

        refused(request("doctors:read").with(httpBasic(website, SECRET)), 400, "unauthorized_client");
    }

    @Test
    void wrongSecretIsInvalidClient() throws Exception {
        refused(request("doctors:read").with(httpBasic(machine, "wrong")), 401, "invalid_client");
    }

    @Test
    void aMachineTokenIsNotAPersonForUserinfo() throws Exception {
        String accessToken = JsonPath.read(mvc.perform(request(null).with(httpBasic(machine, SECRET)))
                .andReturn().getResponse().getContentAsString(), "$.access_token");

        mvc.perform(get("/userinfo").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE,
                        "Bearer realm=\"agentpass\", error=\"insufficient_scope\", scope=\"openid\""));
    }

    @Test
    void discoveryListsEveryGrant() throws Exception {
        String body = mvc.perform(get("/.well-known/openid-configuration"))
                .andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<List<String>>read(body, "$.grant_types_supported"))
                .containsExactly("authorization_code", "refresh_token", "client_credentials",
                        "urn:ietf:params:oauth:grant-type:token-exchange", "urn:openid:params:grant-type:ciba");
    }

    private String machineClient(List<String> scopes, List<String> grantTypes) {
        String id = "machine-" + UUID.randomUUID();
        clients.save(Client.confidential(id, "Machine", ClientSecrets.hash(SECRET), List.of(), scopes, grantTypes));
        return id;
    }

    private static MockHttpServletRequestBuilder request(String scope) {
        MockHttpServletRequestBuilder request = post("/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "client_credentials");
        if (scope != null) {
            request.formField("scope", scope);
        }
        return request;
    }

    private void refused(MockHttpServletRequestBuilder request, int status, String error) throws Exception {
        mvc.perform(request)
                .andExpect(status().is(status))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.access_token").doesNotExist());
    }
}
