package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicLong;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.web.FixedWindowCounter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The per-address limit on failed client logins, with the production default of 50 failures per 15 minutes.
 */
class ClientAuthLimiterTest {

    private static final String IP = "203.0.113.7";

    private final FixedWindowCounter counters = mock(FixedWindowCounter.class);
    private final AuditService audit = mock(AuditService.class);
    private final AtomicLong count = new AtomicLong();
    private final ClientAuthLimiter limiter = new ClientAuthLimiter(counters, audit,
            ClientAuthLimiter.DEFAULT_MAX_FAILURES);

    @BeforeEach
    void setUp() {
        when(counters.increment(eq(ClientAuthLimiter.KEY_PREFIX + IP), eq(ClientAuthLimiter.WINDOW)))
                .thenAnswer(invocation -> count.incrementAndGet());
    }

    @Test
    void anAddressIsBlockedOnceItReachesTheLimit() {
        for (int i = 1; i < ClientAuthLimiter.DEFAULT_MAX_FAILURES; i++) {
            limiter.recordFailure(IP);
        }
        assertThat(limiter.isBlocked(IP)).isFalse();

        limiter.recordFailure(IP);

        assertThat(limiter.isBlocked(IP)).isTrue();
        assertThat(limiter.isBlocked("198.51.100.1")).as("other addresses").isFalse();
    }

    @Test
    void theBlockIsAuditedOnceWithTheAddress() {
        for (int i = 0; i < ClientAuthLimiter.DEFAULT_MAX_FAILURES + 5; i++) {
            limiter.recordFailure(IP);
        }

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, times(1)).record(event.capture());
        assertThat(event.getValue().type()).isEqualTo(AuditEventType.CLIENT_AUTH_RATE_LIMITED);
        assertThat(event.getValue().result()).isEqualTo(AuditResult.BLOCKED);
        assertThat(event.getValue().ip()).isEqualTo(IP);
    }

    @Test
    void aCopyThatSeesTheSharedCountAboveTheLimitBlocksToo() {
        // Another server copy counted the first 60 failures; this copy learns at its first failure.
        count.set(60);

        limiter.recordFailure(IP);

        assertThat(limiter.isBlocked(IP)).isTrue();
        verify(audit, never()).record(any());
    }

    @Test
    void askingWhetherAnAddressIsBlockedNeverCallsRedis() {
        limiter.isBlocked(IP);

        verifyNoInteractions(counters);
    }

    @Test
    void withoutAnAddressNothingIsCounted() {
        limiter.recordFailure(null);

        verify(counters, never()).increment(anyString(), any());
        assertThat(limiter.isBlocked(null)).isFalse();
    }
}
