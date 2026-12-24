package lk.agentpass.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request an id that ties together what it left behind: its log lines ({@code request=...}), its audit
 * rows ({@code audit_events.correlation_id}) and the {@value #HEADER} header of the answer, which a user can quote.
 *
 * <p>AgentPass always makes the id itself. One sent by the caller is ignored: it could copy another request's id, or
 * carry text meant for the log.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationId extends OncePerRequestFilter {

    public static final String HEADER = "X-Correlation-Id";
    static final String MDC_KEY = "request_id";
    private static final String ATTRIBUTE = CorrelationId.class.getName();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID id = UUID.randomUUID();
        request.setAttribute(ATTRIBUTE, id);
        response.setHeader(HEADER, id.toString());
        try (MDC.MDCCloseable ignored = MDC.putCloseable(MDC_KEY, id.toString())) {
            chain.doFilter(request, response);
        }
    }

    /** The id of the request being served, or {@code null} outside one (a scheduled job). */
    public static UUID current() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(ATTRIBUTE) instanceof UUID id ? id : null;
    }
}
