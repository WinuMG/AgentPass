package lk.agentpass.config;

import java.util.List;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.GrantTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Registers the development clients ({@code -Dspring-boot.run.profiles=dev}). Never active in production: the
 * secrets below are public.
 *
 * <ul>
 *   <li>{@code test-app}: the demo website (authorization code + PKCE, refresh, and client credentials for the
 *       documentation's curl example);</li>
 *   <li>{@code bench}: a machine client for the week 8 load test (client credentials only);</li>
 *   <li>{@code medibot-mcp}: the MediBot MCP server, an API that checks payment tokens with {@code /introspect} and
 *       reports blocked tool calls to {@code /audit/events}.</li>
 * </ul>
 * A client that already exists is brought up to date, so an older dev database gets new grant types and scopes.
 */
@Component
@Profile("dev")
public class DevDataLoader implements ApplicationRunner {

    static final String TEST_APP_ID = "test-app";
    static final String TEST_APP_SECRET = "test-secret";
    static final String BENCH_ID = "bench";
    static final String BENCH_SECRET = "bench-secret";
    static final String MEDIBOT_MCP_ID = "medibot-mcp";
    static final String MEDIBOT_MCP_SECRET = "medibot-mcp-secret";

    private static final Logger LOG = LoggerFactory.getLogger(DevDataLoader.class);

    private final ClientRepository clients;

    public DevDataLoader(ClientRepository clients) {
        this.clients = clients;
    }

    @Override
    public void run(ApplicationArguments args) {
        register(Client.confidential(
                TEST_APP_ID,
                "Test App",
                ClientSecrets.hash(TEST_APP_SECRET),
                List.of("http://localhost:3000/callback"),
                List.of("openid", "profile", "email", "doctors:read"),
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN, GrantTypes.CLIENT_CREDENTIALS)));
        register(Client.confidential(
                BENCH_ID,
                "Load test client",
                ClientSecrets.hash(BENCH_SECRET),
                List.of(),
                List.of("doctors:read"),
                List.of(GrantTypes.CLIENT_CREDENTIALS)));
        // The MediBot MCP server, a trusted API (agentpass.introspection-clients); it gets no grant.
        register(Client.confidential(
                MEDIBOT_MCP_ID,
                "MediBot MCP server",
                ClientSecrets.hash(MEDIBOT_MCP_SECRET),
                List.of(),
                List.of(),
                List.of()));
    }

    private void register(Client wanted) {
        Client existing = clients.findById(wanted.getId()).orElse(null);
        if (existing == null) {
            clients.save(wanted);
            LOG.info("Registered dev client {}", wanted.getId());
        } else if (existing.updateFrom(wanted)) {
            clients.save(existing);
            LOG.info("Updated dev client {}", wanted.getId());
        }
    }
}
