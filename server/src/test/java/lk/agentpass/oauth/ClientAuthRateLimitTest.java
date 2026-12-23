package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * After too many wrong client secrets from one address, further wrong ones get 429 there and only there. The right
 * secret always works, so nobody can lock an app out. The limit is lowered to 3 here; production uses 50.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "agentpass.client-auth-max-failures=3")
@AutoConfigureMockMvc
class ClientAuthRateLimitTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private JdbcTemplate jdbc;

    private String clientId;
    private String attacker;

    @BeforeEach
    void setUp() {
        clientId = "machine-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "Machine", ClientSecrets.hash("right-secret"),
                List.of(), List.of("doctors:read"), List.of(GrantTypes.CLIENT_CREDENTIALS)));
        // A fresh address per test: blocks are remembered for 15 minutes.
        attacker = "203.0.113." + (1 + (int) (Math.random() * 250));
    }

    @Test
    void afterTheLimitWrongSecretsGet429ButTheRightSecretStillWorks() throws Exception {
        for (int i = 0; i < 3; i++) {
            token("wrong-secret", attacker).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("invalid_client"));
        }

        token("wrong-secret", attacker).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("invalid_client"))
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "900"));
        token("right-secret", attacker).andExpect(status().isOk());
        token("wrong-secret", "198.51.100.20").andExpect(status().isUnauthorized());
    }

    @Test
    void theBlockIsInTheAuditLog() throws Exception {
        String address = "192.0.2." + (1 + (int) (Math.random() * 250));
        for (int i = 0; i < 3; i++) {
            token("wrong-secret", address);
        }

        assertThat(jdbc.queryForObject(
                "select count(*) from audit_events where event_type = 'client.auth_rate_limited'"
                        + " and host(ip) = ? and result = 'blocked'", Integer.class, address)).isEqualTo(1);
    }

    private ResultActions token(String secret, String from) throws Exception {
        String basic = Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
        return mvc.perform(post("/token")
                .with(request -> {
                    request.setRemoteAddr(from);
                    return request;
                })
                .header(HttpHeaders.AUTHORIZATION, "Basic " + basic)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "client_credentials"));
    }
}
