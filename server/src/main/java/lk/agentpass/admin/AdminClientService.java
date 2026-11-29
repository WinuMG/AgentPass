package lk.agentpass.admin;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lk.agentpass.agents.AgentRepository;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.User;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * App registrations in the admin console (FR-09). A confidential app's secret is made here, shown to the admin
 * once, and only its SHA-256 hash is stored.
 */
@Service
public class AdminClientService {

    private static final Logger LOG = LoggerFactory.getLogger(AdminClientService.class);
    private static final int SECRET_BYTES = 32;

    private final ClientRepository clients;
    private final AuditService audit;
    private final AgentRepository agents;
    private final SecureRandom random = new SecureRandom();

    public AdminClientService(ClientRepository clients, AgentRepository agents, AuditService audit) {
        this.clients = clients;
        this.agents = agents;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<ClientView> list() {
        List<Client> all = clients.findAll(Sort.by("id"));
        Set<String> agentClients = Set.copyOf(agents.findAgentClientIds(all.stream().map(Client::getId).toList()));
        return all.stream().map(client -> ClientView.of(client, agentClients.contains(client.getId()))).toList();
    }

    @Transactional(readOnly = true)
    public Optional<ClientView> get(String id) {
        return clients.findById(id).map(client -> ClientView.of(client, agents.existsByClientId(id)));
    }

    /**
     * Whether this client is an AI agent's. Those are managed only on the Agents page: changing their scopes or
     * grant types here would get around the agent's own rules (risky scopes, expiry, suspension).
     */
    @Transactional(readOnly = true)
    public boolean isAgentClient(String id) {
        return agents.existsByClientId(id);
    }

    /** Saves a checked registration; the answer carries the secret, the only time anyone sees it. */
    @Transactional
    public Created create(User admin, String id, String name, String type, List<String> redirectUris,
            List<String> scopes, List<String> grantTypes, boolean requirePkce) {
        String secret = null;
        Client client;
        if (Client.TYPE_CONFIDENTIAL.equals(type)) {
            secret = newSecret();
            client = Client.confidential(id, name.strip(), ClientSecrets.hash(secret), redirectUris, scopes,
                    grantTypes);
        } else {
            client = Client.publicClient(id, name.strip(), redirectUris, scopes, grantTypes);
        }
        client.changeRequirePkce(requirePkce);
        Client saved = clients.saveAndFlush(client);
        LOG.info("Admin {} created client {}", admin.getId(), id);
        audit.record(AuditEvent.of(AuditEventType.ADMIN_CLIENT_CREATED).withUser(admin.getId()).withClient(id)
                .withDetails(Map.of("admin_id", admin.getId().toString())));
        return new Created(ClientView.of(saved, false), secret);
    }

    @Transactional
    public Optional<ClientView> update(User admin, String id, String name, List<String> redirectUris,
            List<String> scopes, List<String> grantTypes, boolean requirePkce) {
        Optional<Client> client = clients.findById(id);
        client.ifPresent(found -> {
            found.update(name.strip(), redirectUris, scopes, grantTypes, requirePkce);
            LOG.info("Admin {} updated client {}", admin.getId(), id);
            audit.record(AuditEvent.of(AuditEventType.ADMIN_CLIENT_UPDATED).withUser(admin.getId()).withClient(id)
                    .withDetails(Map.of("admin_id", admin.getId().toString())));
        });
        return client.map(found -> ClientView.of(found, false));
    }

    /** A new secret; the old one stops working at once. Empty for an unknown client. */
    @Transactional
    public Optional<Created> rotateSecret(User admin, String id) {
        return clients.findById(id).map(client -> {
            String secret = newSecret();
            client.replaceSecretHash(ClientSecrets.hash(secret));
            LOG.info("Admin {} rotated the secret of client {}", admin.getId(), id);
            audit.record(AuditEvent.of(AuditEventType.ADMIN_CLIENT_SECRET_ROTATED).withUser(admin.getId())
                    .withClient(id).withDetails(Map.of("admin_id", admin.getId().toString())));
            return new Created(ClientView.of(client, false), secret);
        });
    }

    /** Deletes the app; its refresh tokens and consents go with it (database cascade), so it stops working. */
    @Transactional
    public boolean delete(User admin, String id) {
        if (!clients.existsById(id)) {
            return false;
        }
        clients.deleteById(id);
        LOG.info("Admin {} deleted client {}", admin.getId(), id);
        audit.record(AuditEvent.of(AuditEventType.ADMIN_CLIENT_DELETED).withUser(admin.getId()).withClient(id)
                .withDetails(Map.of("admin_id", admin.getId().toString())));
        return true;
    }

    public boolean exists(String id) {
        return clients.existsById(id);
    }

    private String newSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * An app as the console shows it. Never the secret or its hash.
     *
     * @param type        {@code confidential} or {@code public}
     * @param requirePkce whether {@code /authorize} needs PKCE (always true for a public app)
     * @param agent       the client of an AI agent: shown, but managed on the Agents page
     */
    /**
     * An app as the console shows it.
     *
     * @param dynamic      it registered itself ({@code POST /register}); no admin checked it
     * @param registeredIp where that registration came from, or {@code null}
     */
    public record ClientView(String id, String name, String type, List<String> redirectUris,
            List<String> allowedScopes, List<String> grantTypes, boolean requirePkce, boolean agent,
            boolean dynamic, String registeredIp, Instant createdAt) {

        static ClientView of(Client client, boolean agent) {
            return new ClientView(client.getId(), client.getName(),
                    client.isConfidential() ? Client.TYPE_CONFIDENTIAL : Client.TYPE_PUBLIC,
                    client.getRedirectUris(), client.getAllowedScopes(), client.getGrantTypes(),
                    client.requiresPkce(), agent, client.isDynamic(), client.getRegisteredIp(),
                    client.getCreatedAt());
        }
    }

    /**
     * The answer to creating an app or rotating its secret.
     *
     * @param clientSecret shown once; {@code null} for a public app
     */
    public record Created(ClientView client, String clientSecret) {

        @Override
        public String toString() {
            return "Created[" + client.id() + "]";
        }
    }
}
