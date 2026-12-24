package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import lk.agentpass.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * What a person sees at the bare address and at a wrong one. Over real HTTP: MockMvc never asks for the error page.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ErrorPageTest {

    @LocalServerPort
    private int port;

    @Test
    void theBareAddressLeadsToTheAccountPage() throws Exception {
        HttpResponse<String> answer = get("/", "text/html");

        assertThat(answer.statusCode()).isEqualTo(302);
        assertThat(answer.headers().firstValue("Location").orElseThrow()).endsWith("/account");
    }

    @Test
    void aBrowserAtAWrongAddressGetsOurOwnPageAndTheSameStatus() throws Exception {
        HttpResponse<String> answer = get("/no-such-page", "text/html,application/xhtml+xml");

        assertThat(answer.statusCode()).isEqualTo(403);
        assertThat(answer.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/html");
        assertThat(answer.headers().firstValue("Content-Security-Policy")).isPresent();
        assertThat(answer.body()).doesNotContain("Whitelabel")
                .as("the built user pages (build once without -Dskip.npm)").contains("<div id=\"root\">");
    }

    @Test
    void aProgramAtAWrongAddressStillGetsJson() throws Exception {
        HttpResponse<String> answer = get("/no-such-page", "*/*");

        assertThat(answer.statusCode()).isEqualTo(403);
        assertThat(answer.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
    }

    /** It used to answer 500, so anyone could make AgentPass look broken to the monitoring. */
    @Test
    void nobodyCanAskForTheErrorPageItself() throws Exception {
        assertThat(get("/error", "text/html").statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> get(String path, String accept) throws IOException, InterruptedException {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Accept", accept).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
