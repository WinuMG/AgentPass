package lk.agentpass.audit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Counters for the monitoring dashboard (Day 54), read at {@code /actuator/prometheus} on the management port:
 *
 * <ul>
 *   <li>{@code agentpass.tokens.issued{grant_type}}: authorization_code, refresh_token, client_credentials, ciba,
 *       token_exchange;</li>
 *   <li>{@code agentpass.login.failures{method, reason}}: a wrong password, passkey or code, an unknown or disabled
 *       account, or too many attempts ({@code rate_limited});</li>
 *   <li>{@code agentpass.ciba.decisions{decision}}: approved or denied.</li>
 * </ul>
 * They are counted from the audit events, so the dashboard and the audit log can never disagree. An event written
 * inside a transaction is counted only once that transaction commits: a token that was rolled back was never issued.
 *
 * <p>Every tag value comes from a fixed list (anything else is {@code other}), so no user input ever becomes a label
 * and the number of time series stays small.
 */
@Component
public class AuditMetrics {

    static final String TOKENS_ISSUED = "agentpass.tokens.issued";
    static final String LOGIN_FAILURES = "agentpass.login.failures";
    static final String CIBA_DECISIONS = "agentpass.ciba.decisions";
    static final String OTHER = "other";

    private static final Map<String, String> GRANTS = Map.of(
            "authorization_code", "authorization_code",
            "refresh_token", "refresh_token",
            "client_credentials", "client_credentials",
            "urn:openid:params:grant-type:ciba", "ciba",
            "urn:ietf:params:oauth:grant-type:token-exchange", "token_exchange");
    private static final Set<String> METHODS = Set.of("password", "passkey", "totp");
    private static final Set<String> REASONS = Set.of("bad_password", "bad_passkey", "bad_code", "unknown_account",
            "disabled");

    private final MeterRegistry registry;

    public AuditMetrics(MeterRegistry registry) {
        this.registry = registry;
        // Registered up front, so the dashboard shows 0 instead of "no data" before the first event.
        GRANTS.values().forEach(grant -> tokens(grant));
        registry.counter(CIBA_DECISIONS, "decision", "approved");
        registry.counter(CIBA_DECISIONS, "decision", "denied");
    }

    /** Counts {@code event} if it is one the dashboard shows; after the commit when a transaction is running. */
    void count(AuditEvent event) {
        Counter counter = counterFor(event);
        if (counter == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    counter.increment();
                }
            });
        } else {
            counter.increment();
        }
    }

    private Counter counterFor(AuditEvent event) {
        return switch (event.type()) {
            case TOKEN_ISSUED -> tokens(GRANTS.getOrDefault(text(event, "grant_type"), OTHER));
            case TOKEN_EXCHANGED -> tokens("token_exchange");
            case LOGIN_FAILURE -> loginFailure(event, allowed(text(event, "reason"), REASONS));
            case LOGIN_RATE_LIMITED -> loginFailure(event, "rate_limited");
            case CIBA_APPROVED -> registry.counter(CIBA_DECISIONS, "decision", "approved");
            case CIBA_DENIED -> registry.counter(CIBA_DECISIONS, "decision", "denied");
            default -> null;
        };
    }

    private Counter tokens(String grant) {
        return Counter.builder(TOKENS_ISSUED).description("Tokens issued, by grant type")
                .tag("grant_type", grant).register(registry);
    }

    private Counter loginFailure(AuditEvent event, String reason) {
        return Counter.builder(LOGIN_FAILURES).description("Failed or blocked login attempts")
                .tag("method", allowed(text(event, "method"), METHODS)).tag("reason", reason).register(registry);
    }

    private static String text(AuditEvent event, String key) {
        return event.details().get(key) instanceof String value ? value : null;
    }

    private static String allowed(String value, Set<String> known) {
        return value != null && known.contains(value) ? value : OTHER;
    }
}
