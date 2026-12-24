package lk.agentpass.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import lk.agentpass.web.CorrelationId;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes {@code audit_events}, the logbook of everything important (FR-15). The table refuses UPDATE, DELETE and
 * TRUNCATE (a trigger in V1), so nobody can hide what happened.
 *
 * <ul>
 *   <li>A successful action joins the caller's transaction: the action and its row are saved together or not at
 *       all. Without a caller transaction the row is one autocommit INSERT, its own transaction.</li>
 *   <li>A failure, denial or block is written in a transaction of its own, so a rollback of the surrounding work can
 *       never hide an attempt.</li>
 *   <li>The address is the caller's ({@link HttpServletRequest#getRemoteAddr()}) unless the event names one.</li>
 *   <li>Each row names the request that wrote it ({@link CorrelationId}).</li>
 * </ul>
 */
@Service
public class AuditService {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final AuditMetrics metrics;
    private final TransactionTemplate withCaller;
    private final TransactionTemplate onItsOwn;

    public AuditService(JdbcTemplate jdbc, JsonMapper json, PlatformTransactionManager transactions,
            AuditMetrics metrics) {
        this.metrics = metrics;
        this.jdbc = jdbc;
        this.json = json;
        this.withCaller = new TransactionTemplate(transactions);
        this.withCaller.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.onItsOwn = new TransactionTemplate(transactions);
        this.onItsOwn.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * @throws IllegalArgumentException when {@code details} has a key this event type does not allow
     */
    public void record(AuditEvent event) {
        Set<String> allowed = event.type().detailKeys();
        for (String key : event.details().keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("Audit detail '" + key + "' is not allowed for "
                        + event.type().eventType());
            }
        }
        String ip = event.ip() != null ? event.ip() : currentRequestIp();
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            // No caller transaction (most token endpoints): a single INSERT in autocommit mode is a transaction of its
            // own, committed and durable when it returns, exactly like a new transaction around it, but one database
            // round trip instead of three and no JPA session. On /token this was most of each request's time holding
            // a pooled connection (system hardening review).
            insert(event, ip);
            metrics.count(event);
            return;
        }
        TransactionTemplate transaction = event.result() == AuditResult.SUCCESS ? withCaller : onItsOwn;
        transaction.executeWithoutResult(status -> {
            insert(event, ip);
            // Counted when this transaction commits (see AuditMetrics), so a rolled-back action is never counted.
            metrics.count(event);
        });
    }

    private void insert(AuditEvent event, String ip) {
        jdbc.update("""
                INSERT INTO audit_events (event_type, user_id, agent_id, client_id, scopes, ip, result, details,
                                          correlation_id)
                VALUES (?, ?, ?, ?, ?, CAST(? AS inet), ?, CAST(? AS jsonb), ?)""",
                event.type().eventType(), event.userId(), event.agentId(), event.clientId(),
                event.scopes() == null ? null : event.scopes().toArray(String[]::new),
                ip, event.result().value(), json.writeValueAsString(event.details()), CorrelationId.current());
    }

    /**
     * The address of the request being served, if any. Behind a trusted proxy (AGENTPASS_TRUSTED_PROXIES) Tomcat has
     * already replaced the proxy's address with the client's.
     */
    private static String currentRequestIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest().getRemoteAddr();
        }
        return null;
    }
}
