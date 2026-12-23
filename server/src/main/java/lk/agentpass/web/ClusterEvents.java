package lk.agentpass.web;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Tells every server copy that something it keeps in memory has changed (Redis publish/subscribe), so a change made
 * through one copy takes effect on all of them at once instead of when their memory copies expire.
 *
 * <ul>
 *   <li>{@link #CLIENT_CHANGED}: an app was changed or deleted (its id): every copy forgets its cached app, so an old
 *       secret, a removed scope or a deleted app stops working everywhere at once.</li>
 *   <li>{@link #KEYS_CHANGED}: a signing key was created, promoted or deleted: every copy reloads its keys, so a
 *       deleted (leaked) key is no longer trusted anywhere.</li>
 * </ul>
 * A best-effort speed-up, never the only safeguard: a message that is lost (Redis down, a copy restarting) leaves the
 * caches' own short lifetimes in charge, as before. A failed publish therefore never fails the change itself.
 *
 * <p>The listener container is a Spring bean ({@link ClusterEventsConfig}), so it is stopped and started together with
 * the Redis connections: after they are re-created it subscribes again with every handler registered here.
 */
@Component
public class ClusterEvents {

    public static final String CLIENT_CHANGED = "agentpass:events:client-changed";
    public static final String KEYS_CHANGED = "agentpass:events:keys-changed";

    private static final Logger LOG = LoggerFactory.getLogger(ClusterEvents.class);

    private final StringRedisTemplate redis;
    private final RedisMessageListenerContainer listeners;

    public ClusterEvents(StringRedisTemplate redis,
            @Qualifier(ClusterEventsConfig.LISTENERS) RedisMessageListenerContainer listeners) {
        this.redis = redis;
        this.listeners = listeners;
    }

    /** Calls {@code handler} with each message sent on {@code channel}, by any copy (this one included). */
    public void subscribe(String channel, Consumer<String> handler) {
        listeners.addMessageListener((message, pattern) -> {
            try {
                handler.accept(new String(message.getBody(), StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                LOG.warn("Handling a message on {} failed ({})", channel, e.getClass().getSimpleName());
            }
        }, new ChannelTopic(channel));
    }

    /** Sends {@code message} once the current transaction commits (at once outside one), so no copy acts early. */
    public void publishAfterCommit(String channel, String message) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publish(channel, message);
                }
            });
        } else {
            publish(channel, message);
        }
    }

    private void publish(String channel, String message) {
        try {
            redis.convertAndSend(channel, message);
        } catch (DataAccessException e) {
            LOG.warn("Could not tell the other server copies about a change on {} ({}); their caches catch up when"
                    + " they expire", channel, e.getClass().getSimpleName());
        }
    }
}
