package lk.agentpass.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The dashboard's counters (Day 54) follow the audit events, count only what was committed, and never turn user input
 * into a label.
 */
class AuditMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AuditMetrics metrics = new AuditMetrics(registry);

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void tokensAreCountedByShortGrantName() {
        metrics.count(issued("client_credentials"));
        metrics.count(issued("client_credentials"));
        metrics.count(issued("urn:openid:params:grant-type:ciba"));
        metrics.count(AuditEvent.of(AuditEventType.TOKEN_EXCHANGED));

        assertThat(tokens("client_credentials")).isEqualTo(2);
        assertThat(tokens("ciba")).isEqualTo(1);
        assertThat(tokens("token_exchange")).isEqualTo(1);
        assertThat(tokens("authorization_code")).as("registered up front, shows 0").isZero();
    }

    @Test
    void loginFailuresAndBlocksAreCountedByMethodAndReason() {
        metrics.count(AuditEvent.of(AuditEventType.LOGIN_FAILURE).withResult(AuditResult.FAILURE)
                .withDetails(Map.of("method", "password", "reason", "bad_password")));
        metrics.count(AuditEvent.of(AuditEventType.LOGIN_RATE_LIMITED).withResult(AuditResult.BLOCKED)
                .withDetails(Map.of("method", "totp")));

        assertThat(registry.get(AuditMetrics.LOGIN_FAILURES).tags("method", "password", "reason", "bad_password")
                .counter().count()).isEqualTo(1);
        assertThat(registry.get(AuditMetrics.LOGIN_FAILURES).tags("method", "totp", "reason", "rate_limited")
                .counter().count()).isEqualTo(1);
    }

    @Test
    void cibaDecisionsAreCounted() {
        metrics.count(AuditEvent.of(AuditEventType.CIBA_APPROVED));
        metrics.count(AuditEvent.of(AuditEventType.CIBA_DENIED).withResult(AuditResult.DENIED));
        metrics.count(AuditEvent.of(AuditEventType.CIBA_DENIED).withResult(AuditResult.DENIED));

        assertThat(registry.get(AuditMetrics.CIBA_DECISIONS).tag("decision", "approved").counter().count())
                .isEqualTo(1);
        assertThat(registry.get(AuditMetrics.CIBA_DECISIONS).tag("decision", "denied").counter().count())
                .isEqualTo(2);
    }

    @Test
    void unknownValuesBecomeOtherSoUserInputIsNeverALabel() {
        metrics.count(issued("urn:made-up:" + "x".repeat(50)));
        metrics.count(AuditEvent.of(AuditEventType.LOGIN_FAILURE)
                .withDetails(Map.of("method", "<script>", "reason", "kasun@example.com")));

        assertThat(tokens(AuditMetrics.OTHER)).isEqualTo(1);
        assertThat(registry.get(AuditMetrics.LOGIN_FAILURES).tags("method", "other", "reason", "other")
                .counter().count()).isEqualTo(1);
        assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTags())
                .noneMatch(tag -> tag.getValue().contains("@") || tag.getValue().contains("<")));
    }

    @Test
    void otherEventsAreNotCounted() {
        int before = registry.getMeters().size();

        metrics.count(AuditEvent.of(AuditEventType.LOGIN_SUCCESS).withDetails(Map.of("method", "password")));

        assertThat(registry.getMeters()).hasSize(before);
    }

    @Test
    void insideATransactionOnlyACommitCounts() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.count(issued("refresh_token"));
        assertThat(tokens("refresh_token")).as("not yet committed").isZero();

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(tokens("refresh_token")).isEqualTo(1);
    }

    @Test
    void aRolledBackTokenIsNeverCounted() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.count(issued("refresh_token"));

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertThat(tokens("refresh_token")).isZero();
    }

    private static AuditEvent issued(String grantType) {
        return AuditEvent.of(AuditEventType.TOKEN_ISSUED).withDetails(Map.of("grant_type", grantType));
    }

    private double tokens(String grant) {
        return registry.get(AuditMetrics.TOKENS_ISSUED).tag("grant_type", grant).counter().count();
    }
}
