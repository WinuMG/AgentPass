package lk.agentpass.config;

import java.util.List;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Registers the {@code test-app} client for local development ({@code -Dspring-boot.run.profiles=dev}).
 * Never active in production: the secret below is public.
 */
@Component
@Profile("dev")
public class DevDataLoader implements ApplicationRunner {

    static final String TEST_APP_ID = "test-app";
    static final String TEST_APP_SECRET = "test-secret";

    private static final Logger LOG = LoggerFactory.getLogger(DevDataLoader.class);

    private final ClientRepository clients;

    public DevDataLoader(ClientRepository clients) {
        this.clients = clients;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (clients.existsById(TEST_APP_ID)) {
            return;
        }
        clients.save(Client.confidential(
                TEST_APP_ID,
                "Test App",
                ClientSecrets.hash(TEST_APP_SECRET),
                List.of("http://localhost:3000/callback"),
                List.of("openid", "profile", "email", "doctors:read"),
                List.of("authorization_code", "refresh_token")));
        LOG.info("Registered dev client {}", TEST_APP_ID);
    }
}
