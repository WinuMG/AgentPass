package lk.agentpass.web;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * The Redis subscriber of {@link ClusterEvents}. A bean, not an object {@link ClusterEvents} makes itself, so Spring
 * starts it after the Redis connections and stops it before them (it is a {@code SmartLifecycle}); when the connections
 * are started again it re-subscribes every registered handler instead of keeping a closed connection.
 */
@Configuration(proxyBeanMethods = false)
public class ClusterEventsConfig {

    /** The bean name, so no other listener container (for example one of Spring Session's) is picked by mistake. */
    public static final String LISTENERS = "clusterEventListeners";

    @Bean(LISTENERS)
    RedisMessageListenerContainer clusterEventListeners(RedisConnectionFactory connections) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connections);
        return container;
    }
}
