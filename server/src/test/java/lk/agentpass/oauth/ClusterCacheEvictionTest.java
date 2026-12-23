package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.web.ClusterEvents;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * A change to an app made through another server copy reaches this copy's cache at once (Redis publish/subscribe),
 * not only when the cached copy expires 30 seconds later. Here "another copy" is simulated by changing the row
 * directly in the database (no JPA event on this copy) and sending the message that copy would send.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ClusterCacheEvictionTest {

    @Autowired
    private ClientCache cache;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private ClusterEvents events;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aChangeAnnouncedByAnotherCopyIsSeenAtOnce() {
        String id = "cluster-app-" + UUID.randomUUID();
        clients.save(Client.confidential(id, "App", ClientSecrets.hash("s"), List.of(),
                List.of("doctors:read"), List.of(GrantTypes.CLIENT_CREDENTIALS)));
        assertThat(cache.find(id).orElseThrow().getAllowedScopes()).containsExactly("doctors:read");

        // Another copy takes the scope away and commits: this copy still has its cached app.
        jdbc.update("update clients set allowed_scopes = '{}' where id = ?", id);
        assertThat(cache.find(id).orElseThrow().getAllowedScopes()).containsExactly("doctors:read");

        events.publishAfterCommit(ClusterEvents.CLIENT_CHANGED, id);

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(cache.find(id).orElseThrow().getAllowedScopes()).isEmpty());
    }

    @Test
    void aDeletionAnnouncedByAnotherCopyStopsTheAppAtOnce() {
        String id = "cluster-app-" + UUID.randomUUID();
        clients.save(Client.confidential(id, "App", ClientSecrets.hash("s"), List.of(),
                List.of("doctors:read"), List.of(GrantTypes.CLIENT_CREDENTIALS)));
        assertThat(cache.find(id)).isPresent();

        jdbc.update("delete from clients where id = ?", id);
        events.publishAfterCommit(ClusterEvents.CLIENT_CHANGED, id);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(cache.find(id)).isEmpty());
    }

    @Test
    void deletingAnAppHereAnnouncesItToTheOtherCopiesAfterTheCommit() {
        String id = "cluster-app-" + UUID.randomUUID();
        Client saved = clients.save(Client.confidential(id, "App", ClientSecrets.hash("s"), List.of(),
                List.of("doctors:read"), List.of(GrantTypes.CLIENT_CREDENTIALS)));
        Set<String> heard = ConcurrentHashMap.newKeySet();
        events.subscribe(ClusterEvents.CLIENT_CHANGED, heard::add);
        String probe = "probe-" + id;
        // The new subscription is ready once it hears a probe.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            events.publishAfterCommit(ClusterEvents.CLIENT_CHANGED, probe);
            assertThat(heard).contains(probe);
        });

        clients.delete(saved);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(heard).contains(id));
    }
}
