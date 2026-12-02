package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.web.ClientAddressTest.ClientAddresses;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Behind a reverse proxy AgentPass trusts ({@code AGENTPASS_TRUSTED_PROXIES}, here the test's own 127.0.0.1): the
 * client is the address the proxy reports, so limits count each real client and the audit log names it.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "AGENTPASS_TRUSTED_PROXIES=127.0.0.1/32")
class TrustedProxyClientAddressTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void clearLimits() {
        redis.delete(redis.keys("register:ip:*"));
    }

    @Test
    void theAddressTheProxyReportsIsTheClient() throws Exception {
        HttpResponse<String> response = ClientAddresses.register(port, "203.0.113.9");

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(ClientAddresses.auditedIp(jdbc, ClientAddresses.clientId(response))).isEqualTo("203.0.113.9");
    }

    @Test
    void anAddressTheClientAddedInFrontOfTheProxysIsNotBelieved() throws Exception {
        // The client sent "X-Forwarded-For: 198.51.100.1"; the proxy appended the address it really saw.
        HttpResponse<String> response = ClientAddresses.register(port, "198.51.100.1, 203.0.113.10");

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(ClientAddresses.auditedIp(jdbc, ClientAddresses.clientId(response))).isEqualTo("203.0.113.10");
    }

    @Test
    void eachRealClientHasItsOwnLimit() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(ClientAddresses.register(port, "203.0.113.20").statusCode()).isEqualTo(201);
        }

        assertThat(ClientAddresses.register(port, "203.0.113.20").statusCode()).isEqualTo(429);
        // One noisy client behind the proxy does not block everybody else behind it.
        assertThat(ClientAddresses.register(port, "203.0.113.21").statusCode()).isEqualTo(201);
    }

    @Test
    void theProxysHttpsCounts() throws Exception {
        HttpResponse<Void> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/csrf"))
                        .header("X-Forwarded-Proto", "https").GET().build(),
                HttpResponse.BodyHandlers.discarding());

        assertThat(response.headers().firstValue("Strict-Transport-Security")).isPresent();
    }
}
