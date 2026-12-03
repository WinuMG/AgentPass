package lk.agentpass.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Monitoring (Day 54): health and metrics are served on the separate management port only, and the metrics include
 * AgentPass's own counters and the per-endpoint latency buckets the dashboard needs.
 *
 * <p>Over real HTTP on purpose: MockMvc cannot reach a second port. {@code @AutoConfigureMetrics}: tests turn the
 * Prometheus output off unless asked.
 */
@AutoConfigureMetrics
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class ManagementPortTest {

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @LocalManagementPort
    private int managementPort;

    @Autowired
    private ClientRepository clients;

    @Test
    void thePublicPortNeverServesActuator() throws Exception {
        assertThat(get(port, "/actuator/prometheus").statusCode()).isIn(403, 404);
        assertThat(get(port, "/actuator/health").statusCode()).isIn(403, 404);
    }

    @Test
    void theManagementPortServesHealthAndMetricsWithoutLogin() throws Exception {
        String clientId = "metrics-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "Metrics test", ClientSecrets.hash("s"),
                List.of("https://app.example.com/callback"), List.of("doctors:read"),
                List.of("client_credentials")));
        assertThat(token(clientId, "s").statusCode()).isEqualTo(200);

        assertThat(get(managementPort, "/actuator/health").statusCode()).isEqualTo(200);
        HttpResponse<String> metrics = get(managementPort, "/actuator/prometheus");

        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body())
                .containsPattern("agentpass_tokens_issued_total\\{[^}]*grant_type=\"client_credentials\"[^}]*} [1-9]")
                .contains("agentpass_ciba_decisions_total")
                .contains("http_server_requests_seconds_bucket")
                .doesNotContain("eyJ");
    }

    private HttpResponse<String> get(int onPort, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + onPort + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> token(String clientId, String secret) throws Exception {
        String basic = Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/token"))
                        .header("Authorization", "Basic " + basic)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&scope=doctors:read"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
