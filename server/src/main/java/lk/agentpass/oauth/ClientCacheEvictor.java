package lk.agentpass.oauth;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Clears an app from {@link ClientCache} whenever it is saved, changed or deleted through JPA, wherever in the code
 * that happens (admin console, agents, self-registration, the dev data loader). No change can forget to do it.
 *
 * <p>The cache is looked up when an event happens, not when this listener is made: the cache needs the
 * repository, which needs the JPA set-up that creates this listener.
 */
@Component
public class ClientCacheEvictor {

    private final ObjectProvider<ClientCache> cache;

    public ClientCacheEvictor(ObjectProvider<ClientCache> cache) {
        this.cache = cache;
    }

    @PostPersist
    @PostUpdate
    @PostRemove
    void changed(Client client) {
        cache.getObject().evict(client.getId());
    }
}
