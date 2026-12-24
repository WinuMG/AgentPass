package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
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
            new CannotCreateTransactionException("Could not open JPA EntityManager for transaction")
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
