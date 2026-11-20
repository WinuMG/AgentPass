package lk.agentpass.audit;

import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes {@code audit_events} (append-only: the table refuses UPDATE and DELETE). A first version for agents and
 * consents; week 5 adds logins, tokens and approvals.
 *
 * <p>It joins the caller's transaction, so an action and its audit row are saved together or not at all.
 */
@Service
public class AuditService {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public AuditService(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * @throws IllegalArgumentException when {@code details} has a key this event type does not allow
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEvent event) {
        Set<String> allowed = event.type().detailKeys();
        for (String key : event.details().keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("Audit detail '" + key + "' is not allowed for "
                        + event.type().eventType());
            }
        }
        // TODO(week 5): behind a reverse proxy the address comes from X-Forwarded-For, once the proxy is trusted.
        jdbc.update("""
                INSERT INTO audit_events (event_type, user_id, agent_id, client_id, scopes, ip, result, details)
                VALUES (?, ?, ?, ?, ?, CAST(? AS inet), ?, CAST(? AS jsonb))""",
                event.type().eventType(), event.userId(), event.agentId(), event.clientId(),
                event.scopes() == null ? null : event.scopes().toArray(String[]::new),
                event.ip(), event.result(), json.writeValueAsString(event.details()));
    }
}
