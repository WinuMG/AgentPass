package lk.agentpass.ciba;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;

/**
 * One passkey confirmation approves one risky request, even when the browser's session is read by two requests at
 * once (sessions live in Redis, and each request, on any server copy, works on its own copy).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ApprovalConfirmationClaimTest {

    @Autowired
    private ApprovalConfirmation confirmation;

    @Test
    void theRealCheckIsInUse() {
        assertThat(confirmation).isInstanceOf(PasskeyApprovalConfirmation.class);
    }

    @Test
    void twoCopiesOfTheSessionCanUseOneConfirmationOnlyOnce() {
        String sessionId = UUID.randomUUID().toString();
        Instant confirmedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        assertThat(confirmation.use(confirmedSession(sessionId, confirmedAt))).isTrue();
        assertThat(confirmation.use(confirmedSession(sessionId, confirmedAt))).isFalse();
    }

    @Test
    void manyApprovalsAtTheSameMomentUseItExactlyOnce() throws Exception {
        String sessionId = UUID.randomUUID().toString();
        Instant confirmedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        List<Boolean> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> answers = IntStream.range(0, 16)
                    .mapToObj(i -> pool.submit(() -> confirmation.use(confirmedSession(sessionId, confirmedAt))))
                    .toList();
            for (Future<Boolean> answer : answers) {
                results.add(answer.get());
            }
        }

        assertThat(results).containsOnlyOnce(true);
    }

    @Test
    void aNewConfirmationInTheSameSessionWorksAgain() {
        String sessionId = UUID.randomUUID().toString();
        Instant first = Instant.now().minusSeconds(30).truncatedTo(ChronoUnit.MILLIS);

        assertThat(confirmation.use(confirmedSession(sessionId, first))).isTrue();
        assertThat(confirmation.use(confirmedSession(sessionId, first.plusSeconds(20)))).isTrue();
    }

    @Test
    void theSameTimeInAnotherSessionIsAnotherConfirmation() {
        Instant confirmedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        assertThat(confirmation.use(confirmedSession(UUID.randomUUID().toString(), confirmedAt))).isTrue();
        assertThat(confirmation.use(confirmedSession(UUID.randomUUID().toString(), confirmedAt))).isTrue();
    }

    @Test
    void theConfirmationIsRemovedFromTheSessionEitherWay() {
        MockHttpSession session = confirmedSession(UUID.randomUUID().toString(), Instant.now());

        confirmation.use(session);

        assertThat(session.getAttribute(SessionKeys.PASSKEY_CONFIRMED_AT)).isNull();
        assertThat(confirmation.use(session)).isFalse();
    }

    private static MockHttpSession confirmedSession(String id, Instant confirmedAt) {
        MockHttpSession session = new MockHttpSession(null, id);
        session.setAttribute(SessionKeys.PASSKEY_CONFIRMED_AT, confirmedAt);
        return session;
    }
}
