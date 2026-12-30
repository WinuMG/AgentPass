package lk.agentpass.web;

import io.lettuce.core.RedisCommandExecutionException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * When PostgreSQL or Redis cannot be reached, or Redis has no memory left, answers {@code 503 temporarily_unavailable}
 * with {@code Retry-After} instead of a bare 500, so apps and people know that trying again later helps. Nothing is
 * allowed meanwhile: the request has already failed.
 *
 * <p>A filter and not an exception handler, because the login session is read from Redis before any controller runs.
 * It comes before the session filter, and after {@link CorrelationId} and Spring's metrics filter, so the log line has
 * the request id and the metrics count the 503 the caller got.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class OutageAnswers extends OncePerRequestFilter {

    static final String ERROR = "temporarily_unavailable";
    static final String RETRY_AFTER_SECONDS = "5";
    /** One body for both kinds of caller: OAuth apps read {@code error}, our own pages {@code code} and detail. */
    static final String BODY = """
            {"status": 503, "code": "%1$s", "detail": "%2$s", "error": "%1$s", "error_description": "%2$s"}"""
            .formatted(ERROR, "AgentPass is not available for a moment. Please try again shortly.");
    static final String ERROR_PAGE = "/oauth/error?reason=UNAVAILABLE";

    private static final Logger LOG = LoggerFactory.getLogger(OutageAnswers.class);
    private static final int MAX_CAUSES = 20;
    /** How Redis itself refuses a write when it is full. Its other refusals are our own mistakes and stay a 500. */
    private static final String REDIS_FULL = "OOM command not allowed";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (ServletException | RuntimeException exception) {
            Throwable outage = outageIn(exception);
            if (outage == null || response.isCommitted()) {
                throw exception;
            }
            LOG.error("{} {} refused, PostgreSQL or Redis is not available: {}", request.getMethod(),
                    request.getRequestURI(), outage.toString());
            answer(request, response);
        }
    }

    private static void answer(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.resetBuffer();
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if ("/authorize".equals(request.getRequestURI())) {
            // A person's browser is here, not an app: show our own error page, which needs neither store.
            response.setStatus(HttpStatus.FOUND.value());
            response.setHeader(HttpHeaders.LOCATION, ERROR_PAGE);
            return;
        }
        response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(BODY);
    }

    private static Throwable outageIn(Throwable thrown) {
        Throwable cause = thrown;
        for (int depth = 0; cause != null && depth < MAX_CAUSES; depth++, cause = cause.getCause()) {
            if (cause instanceof DataAccessResourceFailureException || cause instanceof QueryTimeoutException
                    || cause instanceof CannotCreateTransactionException || isRedisFull(cause)) {
                return cause;
            }
        }
        return null;
    }

    private static boolean isRedisFull(Throwable cause) {
        return cause instanceof RedisCommandExecutionException && cause.getMessage() != null
                && cause.getMessage().startsWith(REDIS_FULL);
    }
}
