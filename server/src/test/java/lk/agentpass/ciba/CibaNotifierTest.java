package lk.agentpass.ciba;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The optional ntfy notification, against a small local stand-in for ntfy.sh.
 */
class CibaNotifierTest {

    private static final String APPROVE = "https://id.example.com/approve";

    private final List<Map<String, String>> received = new CopyOnWriteArrayList<>();
    private HttpServer ntfy;
    private volatile int status = 200;

    @BeforeEach
    void start() throws IOException {
        ntfy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ntfy.createContext("/", exchange -> {
            received.add(Map.of(
                    "method", exchange.getRequestMethod(),
                    "path", exchange.getRequestURI().getPath(),
                    "title", String.valueOf(exchange.getRequestHeaders().getFirst("Title")),
                    "click", String.valueOf(exchange.getRequestHeaders().getFirst("Click")),
                    "body", new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        ntfy.start();
    }

    @AfterEach
    void stop() {
        ntfy.stop(0);
    }

    @Test
    void itSaysOnlyThatAnAgentIsWaitingAndLinksToTheApprovalPage() throws Exception {
        notifier("kasun-x7Q2").requested().get(5, TimeUnit.SECONDS);

        assertThat(received).singleElement().satisfies(request -> {
            assertThat(request).containsEntry("method", "POST").containsEntry("path", "/kasun-x7Q2")
                    .containsEntry("title", "AgentPass").containsEntry("click", APPROVE)
                    .containsEntry("body", CibaNotifier.TEXT);
        });
    }

    @Test
    void offWithoutATopic() throws Exception {
        CibaNotifier off = new CibaNotifier("", url(), APPROVE, Executors.newVirtualThreadPerTaskExecutor());

        off.requested().get(1, TimeUnit.SECONDS);

        assertThat(off.isEnabled()).isFalse();
        assertThat(received).isEmpty();
    }

    @Test
    void aRefusalOrADeadServerIsOnlyLogged() throws Exception {
        status = 500;
        notifier("topic").requested().get(5, TimeUnit.SECONDS);
        ntfy.stop(0);

        new CibaNotifier("topic", url(), APPROVE, Executors.newVirtualThreadPerTaskExecutor())
                .requested().get(10, TimeUnit.SECONDS);

        assertThat(received).hasSize(1);
    }

    @Test
    void aBadTopicOrUrlStopsTheStart() {
        assertThatThrownBy(() -> notifier("../admin")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new CibaNotifier("topic", "file:///etc", APPROVE, Runnable::run))
                .isInstanceOf(IllegalStateException.class);
    }

    private CibaNotifier notifier(String topic) {
        return new CibaNotifier(topic, url() + "/", APPROVE, Executors.newVirtualThreadPerTaskExecutor());
    }

    private String url() {
        return "http://127.0.0.1:" + ntfy.getAddress().getPort();
    }
}
