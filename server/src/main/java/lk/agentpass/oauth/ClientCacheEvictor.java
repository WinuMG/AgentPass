package lk.agentpass.oauth;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;
import lk.agentpass.web.ClusterEvents;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Clears an app from {@link ClientCache} whenever it is saved, changed or deleted through JPA, wherever in the code
 * that happens (admin console, agents, self-registration, the dev data loader). No change can forget to do it.
 *
 * <p>Every other server copy is told too ({@link ClusterEvents#CLIENT_CHANGED}, once the change is committed) and
 * forgets its copy at once, instead of using it for up to {@link ClientCache#TTL} more.
 *
 * <p>The cache is looked up when an event happens, not when this listener is made: the cache needs the
 * repository, which needs the JPA set-up that creates this listener.
 */
@Component
public class ClientCacheEvictor implements SmartInitializingSingleton {

    private final ObjectProvider<ClientCache> cache;
    private final ObjectProvider<ClusterEvents> events;

    public ClientCacheEvictor(ObjectProvider<ClientCache> cache, ObjectProvider<ClusterEvents> events) {
        this.cache = cache;
        this.events = events;
    }

    @PostPersist
    @PostUpdate
    @PostRemove
    void changed(Client client) {
        cache.getObject().evict(client.getId());
        events.getObject().publishAfterCommit(ClusterEvents.CLIENT_CHANGED, client.getId());
    }

    /** Listens for changes made through the other server copies. */
    @Override
    public void afterSingletonsInstantiated() {
        events.getObject().subscribe(ClusterEvents.CLIENT_CHANGED, clientId -> cache.getObject().forget(clientId));
    }
}
