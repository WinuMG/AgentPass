package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import lk.agentpass.TestcontainersConfiguration;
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
 * Who is calling, when nobody is configured as a trusted proxy ({@code AGENTPASS_TRUSTED_PROXIES} empty, the
 * default): the address of the connection, whatever {@code X-Forwarded-For} claims. Otherwise anyone could pick a new
 * address for every request and walk past every per-IP limit, or write a false address into the audit log.
 *
 * <p>Over real HTTP on purpose: MockMvc skips Tomcat, and Tomcat's RemoteIpValve is what reads the header.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ClientAddressTest {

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
    void aForwardedForHeaderFromAnyoneIsIgnored() throws Exception {
        HttpResponse<String> response = ClientAddresses.register(port, "203.0.113.9");

        assertThat(response.statusCode()).isEqualTo(201);
        String clientId = ClientAddresses.clientId(response);
        assertThat(ClientAddresses.auditedIp(jdbc, clientId)).isEqualTo("127.0.0.1");
        assertThat(jdbc.queryForObject("select registered_ip from clients where id = ?", String.class, clientId))
                .isEqualTo("127.0.0.1");
    }

    @Test
    void aNewForwardedAddressForEveryRequestDoesNotEscapeTheLimit() throws Exception {
        for (int i = 1; i <= 10; i++) {
            assertThat(ClientAddresses.register(port, "203.0.113." + i).statusCode()).isEqualTo(201);
        }

        assertThat(ClientAddresses.register(port, "203.0.113.99").statusCode()).isEqualTo(429);
    }

    @Test
    void aForwardedProtocolFromAnyoneIsIgnored() throws Exception {
        // A trusted proxy's "https" would make Tomcat mark the request secure; nobody else may.
        HttpResponse<Void> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/csrf"))
                        .header("X-Forwarded-Proto", "https").GET().build(),
                HttpResponse.BodyHandlers.discarding());

        assertThat(response.headers().allValues("Strict-Transport-Security")).isEmpty();
    }

    /** Shared by this test and {@link TrustedProxyClientAddressTest}. */
    static final class ClientAddresses {

        private ClientAddresses() {
        }

        /** A self-registration (no CSRF, rate limited per address, audited with the address). */
        static HttpResponse<String> register(int port, String forwardedFor) throws IOException, InterruptedException {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/register"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"client_name": "Address test", "application_type": "native",
                             "redirect_uris": ["http://127.0.0.1:9999/callback"]}"""));
            if (forwardedFor != null) {
                request.header("X-Forwarded-For", forwardedFor);
            }
            return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        static String clientId(HttpResponse<String> response) {
            return JsonPath.read(response.body(), "$.client_id");
        }

        static String auditedIp(JdbcTemplate jdbc, String clientId) {
            return jdbc.queryForObject("select host(ip) from audit_events where event_type = 'client.registered'"
                    + " and client_id = ?", String.class, clientId);
        }
    }
}
