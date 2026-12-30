package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lettuce.core.RedisCommandExecutionException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.json.JsonMapper;

/** Redis or PostgreSQL down: "try again later", and never a bare 500. Any other failure is left alone. */
class OutageAnswersTest {

    private final OutageAnswers filter = new OutageAnswers();

    static RuntimeException[] outages() {
        return new RuntimeException[] {
            new RedisConnectionFailureException("Unable to connect to Redis"),
            new QueryTimeoutException("Redis command timed out"),
            new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection"),
            new CannotCreateTransactionException("Could not open JPA EntityManager for transaction"),
            redisRefusal("OOM command not allowed when used memory > 'maxmemory'.")
        };
    }

    @ParameterizedTest
    @MethodSource("outages")
    void anAppIsToldToTryAgainLater(RuntimeException outage) throws Exception {
        MockHttpServletResponse response = send("/token", new ServletException("Request processing failed", outage));

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isEqualTo("5");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getContentType()).startsWith("application/json");
        Map<?, ?> body = new JsonMapper().readValue(response.getContentAsString(), Map.class);
        assertThat(body.get("error")).isEqualTo("temporarily_unavailable").isEqualTo(body.get("code"));
        assertThat(body.get("detail")).isEqualTo(body.get("error_description"));
        assertThat(response.getContentAsString()).doesNotContain("Redis", "JDBC", "JPA");
    }

    @Test
    void theSessionFiltersOwnFailureCountsToo() throws Exception {
        assertThat(send("/api/account", new QueryTimeoutException("Redis command timed out")).getStatus())
                .isEqualTo(503);
    }

    @Test
    void aPersonInTheMiddleOfALoginSeesAPage() throws Exception {
        MockHttpServletResponse response = send("/authorize", outages()[0]);

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Location")).isEqualTo("/oauth/error?reason=UNAVAILABLE");
    }

    @Test
    void otherFailuresStayWhatTheyAre() {
        DataIntegrityViolationException bug = new DataIntegrityViolationException("duplicate key");

        assertThatThrownBy(() -> send("/token", bug)).isSameAs(bug);
    }

    /** Redis answered, so it is not an outage: our own command was wrong, and that must be seen. */
    @ParameterizedTest
    @ValueSource(strings = {"WRONGTYPE Operation against a key holding the wrong kind of value",
        "ERR value is not an integer or out of range", "NOPERM this user has no permissions to run the 'set' command",
        "ERR the text OOM command not allowed somewhere else in the message"})
    void anyOtherRefusalOfRedisStaysAnError(String message) {
        RuntimeException refusal = redisRefusal(message);

        assertThatThrownBy(() -> send("/token", refusal)).isSameAs(refusal);
    }

    @Test
    void theSameWordsFromElsewhereAreNotRedis() {
        IllegalStateException bug = new IllegalStateException("OOM command not allowed");

        assertThatThrownBy(() -> send("/token", bug)).isSameAs(bug);
    }

    private static RuntimeException redisRefusal(String message) {
        return new RedisSystemException("Error in execution", new RedisCommandExecutionException(message));
    }

    private MockHttpServletResponse send(String path, Exception failure) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (request, answer) -> {
            answer.getWriter().write("half an answer");
            if (failure instanceof ServletException wrapped) {
                throw wrapped;
            }
            throw (RuntimeException) failure;
        };
        filter.doFilter(new MockHttpServletRequest("POST", path), response, chain);
        return response;
    }
}
