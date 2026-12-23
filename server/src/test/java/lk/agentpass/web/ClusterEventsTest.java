package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The rules that make {@link ClusterEvents} a safe speed-up: a change is announced only after it is saved, and a
 * failing announcement or a failing handler never breaks the change or the other handlers.
 */
class ClusterEventsTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RedisMessageListenerContainer listeners = mock(RedisMessageListenerContainer.class);
    private final ClusterEvents events = new ClusterEvents(redis, listeners);

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void insideATransactionTheMessageWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        events.publishAfterCommit(ClusterEvents.CLIENT_CHANGED, "app-1");

        verify(redis, never()).convertAndSend(any(), any());
        List<TransactionSynchronization> waiting = new ArrayList<>(
                TransactionSynchronizationManager.getSynchronizations());
        waiting.forEach(TransactionSynchronization::afterCommit);
        verify(redis).convertAndSend(ClusterEvents.CLIENT_CHANGED, "app-1");
    }

    @Test
    void outsideATransactionItIsSentAtOnce() {
        events.publishAfterCommit(ClusterEvents.KEYS_CHANGED, "kid-1");

        verify(redis).convertAndSend(ClusterEvents.KEYS_CHANGED, "kid-1");
    }

    @Test
    void aFailedAnnouncementNeverFailsTheChange() {
        doThrow(new RedisConnectionFailureException("down")).when(redis).convertAndSend(any(), any());

        assertThatCode(() -> events.publishAfterCommit(ClusterEvents.CLIENT_CHANGED, "app-1"))
                .doesNotThrowAnyException();
    }

    @Test
    void aFailingHandlerIsLoggedAndTheListenerKeepsWorking() {
        List<String> seen = new ArrayList<>();
        events.subscribe(ClusterEvents.CLIENT_CHANGED, body -> {
            seen.add(body);
            throw new IllegalStateException("handler bug");
        });
        ArgumentCaptor<MessageListener> listener = ArgumentCaptor.forClass(MessageListener.class);
        verify(listeners).addMessageListener(listener.capture(), eq(new ChannelTopic(ClusterEvents.CLIENT_CHANGED)));

        for (String body : List.of("app-1", "app-2")) {
            assertThatCode(() -> listener.getValue().onMessage(new DefaultMessage(
                    ClusterEvents.CLIENT_CHANGED.getBytes(StandardCharsets.UTF_8),
                    body.getBytes(StandardCharsets.UTF_8)), null)).doesNotThrowAnyException();
        }
        assertThat(seen).containsExactly("app-1", "app-2");
    }
}
