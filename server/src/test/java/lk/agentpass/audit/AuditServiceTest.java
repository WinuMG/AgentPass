package lk.agentpass.audit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link AuditService} only writes the details keys an event type allows, so nothing secret slips into the log.
 */
class AuditServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AuditMetrics metrics = mock(AuditMetrics.class);
    private final AuditService audit = new AuditService(jdbc, JsonMapper.builder().build(), transactions, metrics);

    @Test
    void withoutACallerTransactionTheRowIsOneAutocommitInsertAndIsCountedAtOnce() {
        AuditEvent event = AuditEvent.of(AuditEventType.TOKEN_ISSUED)
                .withDetails(Map.of("grant_type", "client_credentials"));

        audit.record(event);

        verify(jdbc).update(anyString(), eq("token.issued"), any(), any(), any(), any(), any(), eq("success"),
                anyString(), isNull());
        verify(metrics).count(event);
        verifyNoInteractions(transactions);
    }

    @Test
    void aDetailKeyTheEventDoesNotAllowIsRefusedAndNothingIsWritten() {
        AuditEvent event = AuditEvent.of(AuditEventType.AGENT_REGISTERED)
                .withDetails(Map.of("name", "MediBot", "client_secret", "s3cret"));

        assertThatThrownBy(() -> audit.record(event)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("client_secret").hasMessageNotContaining("s3cret");
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }
}
