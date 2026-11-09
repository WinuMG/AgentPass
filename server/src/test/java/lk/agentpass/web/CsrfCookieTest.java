package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import lk.agentpass.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * The CSRF cookie as a real browser receives it, over real HTTP.
 *
 * <p>Not done with MockMvc on purpose: its {@code csrf()} helper swaps the CSRF store inside Spring Security's
 * filter for a test store, and that swap stays for every later test sharing the Spring context.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class CsrfCookieTest {

    @LocalServerPort
    private int port;

    @Test
    void csrfEndpointSetsAReadableSameSiteCookie() throws IOException, InterruptedException {
        HttpResponse<Void> response = get("/api/auth/csrf");

        assertThat(response.statusCode()).isEqualTo(204);
        String cookie = xsrfCookie(response.headers().allValues("Set-Cookie"));
        // Readable by the React app (no HttpOnly), never sent along by other sites' requests (SameSite=Lax).
        assertThat(cookie).contains("SameSite=Lax").contains("Path=/").doesNotContainIgnoringCase("HttpOnly");
    }

    @Test
    void postWithoutTheHeaderIsRefusedEvenWithTheCookie() throws IOException, InterruptedException {
        String cookie = xsrfCookie(get("/api/auth/csrf").headers().allValues("Set-Cookie")).split(";")[0];

        HttpResponse<Void> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/logout"))
                        .header("Cookie", cookie)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.discarding());

        assertThat(response.statusCode()).isEqualTo(403);
    }

    @Test
    void postWithTheHeaderIsAccepted() throws IOException, InterruptedException {
        String cookie = xsrfCookie(get("/api/auth/csrf").headers().allValues("Set-Cookie")).split(";")[0];
        String token = cookie.substring("XSRF-TOKEN=".length());

        HttpResponse<Void> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/logout"))
                        .header("Cookie", cookie)
                        .header("X-XSRF-TOKEN", token)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.discarding());

        assertThat(response.statusCode()).isEqualTo(204);
    }

    private HttpResponse<Void> get(String path) throws IOException, InterruptedException {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.discarding());
    }

    private static String xsrfCookie(List<String> setCookieHeaders) {
        return setCookieHeaders.stream()
                .filter(header -> header.startsWith("XSRF-TOKEN="))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No XSRF-TOKEN cookie in " + setCookieHeaders));
    }
}
