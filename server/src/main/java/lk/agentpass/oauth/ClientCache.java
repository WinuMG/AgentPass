package lk.agentpass.oauth;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Apps by id, kept in memory for {@link #TTL} (Day 53): every token request and every introspection needs the app,
 * and reading it from the database each time was most of the work on {@code /token}.
 *
 * <ul>
 *   <li>Every change to an app on this server (admin edit, new secret, delete, agent change) calls {@link #evict},
 *       which takes effect once the change is committed, so this server never uses an old copy.</li>
 *   <li>Every other server copy is told at once ({@link ClientCacheEvictor}, Redis publish/subscribe). Only when that
 *       message is lost (Redis down) may another copy use its old copy, for at most {@link #TTL}
 *       (docs/threat-model.md, "Accepted risks").</li>
 *   <li>Unknown ids are never cached, so made-up client ids cannot fill the memory.</li>
 * </ul>
 * The {@link Client} returned is shared: callers read it and never change it. Code that changes an app reads it
 * from {@link ClientRepository}, not from here.
 */
@Component
public class ClientCache {

    static final Duration TTL = Duration.ofSeconds(30);
    private static final int MAX_APPS = 10_000;

    private final ClientRepository clients;
    private final Cache<String, Client> cache = Caffeine.newBuilder()
            .maximumSize(MAX_APPS)
            .expireAfterWrite(TTL)
            .build();

    public ClientCache(ClientRepository clients) {
        this.clients = clients;
    }

    public Optional<Client> find(String clientId) {
        Client cached = cache.getIfPresent(clientId);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<Client> found = clients.findById(clientId);
        found.ifPresent(client -> cache.put(clientId, client));
        return found;
    }

    /** Forgets the app on this server copy only (a change made through another copy). */
    void forget(String clientId) {
        cache.invalidate(clientId);
    }

    /**
     * Forgets the app, after the current transaction commits (at once outside one): otherwise another request could
     * read the old row before the commit and keep it for 30 more seconds.
     */
    public void evict(String clientId) {
        cache.invalidate(clientId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.invalidate(clientId);
                }
            });
        }
    }
}
