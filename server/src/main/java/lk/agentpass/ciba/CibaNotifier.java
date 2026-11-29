package lk.agentpass.ciba;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import lk.agentpass.config.AgentPassProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * An optional phone notification when an agent asks for approval (CIBA, FR-13), through ntfy
 * ({@code POST https://ntfy.sh/<topic>}). Off unless {@code agentpass.ciba.ntfy-topic} is set.
 *
 * <p>ntfy.sh is a public service: anyone who knows the topic can read what is sent. So the notification carries
 * nothing about the request (no message, no email, no agent name), only "an agent is waiting" and the link to
 * {@code /approve}, where the user logs in to see the details. It is sent in the background with short timeouts;
 * a failure is logged and changes nothing about the request.
 */
@Component
public class CibaNotifier {

    static final String TEXT = "An AI agent is waiting for your approval";
    private static final Pattern TOPIC = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final Logger LOG = LoggerFactory.getLogger(CibaNotifier.class);

    private final String endpoint;
    private final String approveLink;
    private final HttpClient http;
    private final Executor executor;

    @Autowired
    public CibaNotifier(@Value("${agentpass.ciba.ntfy-topic:}") String topic,
            @Value("${agentpass.ciba.ntfy-url:https://ntfy.sh}") String url, AgentPassProperties properties) {
        this(topic, url, properties.issuer() + "/approve", Executors.newVirtualThreadPerTaskExecutor());
    }

    CibaNotifier(String topic, String url, String approveLink, Executor executor) {
        if (topic == null || topic.isBlank()) {
            this.endpoint = null;
        } else {
            if (!TOPIC.matcher(topic).matches()) {
                throw new IllegalStateException("agentpass.ciba.ntfy-topic may only have letters, digits, - and _");
            }
            URI base = URI.create(url);
            if (!"https".equals(base.getScheme()) && !"http".equals(base.getScheme())) {
                throw new IllegalStateException("agentpass.ciba.ntfy-url must be an http(s) URL");
            }
            this.endpoint = url.replaceAll("/+$", "") + "/" + topic;
        }
        this.approveLink = approveLink;
        this.executor = executor;
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public boolean isEnabled() {
        return endpoint != null;
    }

    /** Sends "an agent is waiting" in the background; done at once when notifications are off. */
    public CompletableFuture<Void> requested() {
        if (!isEnabled()) {
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.runAsync(this::send, executor);
    }

    private void send() {
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(TIMEOUT)
                .header("Title", "AgentPass")
                .header("Click", approveLink)
                .header("Tags", "lock")
                .header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(TEXT, StandardCharsets.UTF_8))
                .build();
        try {
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status >= 300) {
                // The topic is a secret: never in the log.
                LOG.warn("The approval notification was refused (HTTP {})", status);
            }
        } catch (IOException e) {
            LOG.warn("The approval notification could not be sent ({})", e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
