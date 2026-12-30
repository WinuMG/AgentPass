package lk.agentpass.agents;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lk.agentpass.admin.ClientRules;
import lk.agentpass.agents.AgentRules.Registration;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.consents.Consent;
import lk.agentpass.consents.ConsentRepository;
import lk.agentpass.consents.ConsentRevocations;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.GrantTypes;
import lk.agentpass.web.Secrets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Registers and manages AI agents (FR-10). An agent is a row in {@code agents} plus a confidential client, always
 * saved together with its audit row in one transaction. The client secret is shown to the admin once; only its
 * SHA-256 hash is stored.
 */
@Service
public class AgentService {

    private static final Logger LOG = LoggerFactory.getLogger(AgentService.class);
    private static final int ID_ATTEMPTS = 5;
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt");
    private static final int SLUG_LENGTH = 60;
    private static final char[] BASE32 = "abcdefghijklmnopqrstuvwxyz234567".toCharArray();

    /**
     * An agent's client: the code flow (users give it permission on the consent page, PKCE required), its own
     * tokens, and later Token Exchange and CIBA. No refresh_token, so no token can outlive the user's consent.
     */
    static final List<String> GRANT_TYPES = List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.CLIENT_CREDENTIALS,
            GrantTypes.TOKEN_EXCHANGE, GrantTypes.CIBA);

    /** What happened to a suspend / activate / delete / rotate request. */
    public enum Outcome {
        DONE, NOT_FOUND, REVOKED, EXPIRED
    }

    private final AgentRepository agents;
    private final ClientRepository clients;
    private final UserRepository users;
    private final AuditService audit;
    private final ConsentRepository consents;
    private final ConsentRevocations revocations;
    private final Clock clock;
    private final ResourceServers resources;
    private final SecureRandom random = new SecureRandom();

    public AgentService(AgentRepository agents, ClientRepository clients, UserRepository users, AuditService audit,
            ConsentRepository consents, ConsentRevocations revocations, Clock clock, ResourceServers resources) {
        this.agents = agents;
        this.clients = clients;
        this.users = users;
        this.audit = audit;
        this.consents = consents;
        this.revocations = revocations;
        this.clock = clock;
        this.resources = resources;
    }

    /** The problems with a registration, by field; empty when it can be saved. */
    @Transactional(readOnly = true)
    public Map<String, String> check(Registration registration) {
        Optional<User> owner = registration.owner().flatMap(users::findById);
        Map<String, String> errors = new LinkedHashMap<>(AgentRules.check(registration, owner, clock.instant()));
        // An agent's APIs must be ones AgentPass knows (agentpass.resources): otherwise every exchange would fail.
        List<String> asked = registration.allowedResources();
        for (int i = 0; i < asked.size(); i++) {
            String field = "allowedResources[" + i + "]";
            if (!errors.containsKey(field) && resources.find(asked.get(i)).isEmpty()) {
                errors.put(field, "Not a known API: " + resourceNames());
            }
        }
        return errors;
    }

    /** "Known APIs: https://mcp.medibot.local", for the field error. */
    private String resourceNames() {
        return resources.resources().isEmpty() ? "none is configured (agentpass.resources)"
                : "known APIs are " + String.join(", ",
                        resources.resources().stream().map(ResourceServers.Api::uri).toList());
    }

    /**
     * Saves a registration that {@link #check} accepted. The answer carries the secret, the only time anyone sees it.
     *
     * @throws IllegalArgumentException when the registration is not valid (call {@link #check} first)
     */
    @Transactional
    public Registered register(User admin, Registration registration, String ip) {
        Map<String, String> errors = check(registration);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Invalid agent registration: " + errors.keySet());
        }
        Instant now = clock.instant();
        String name = registration.name().strip();
        String clientId = newClientId(name);
        String secret = Secrets.random();
        clients.saveAndFlush(Client.confidential(clientId, name, ClientSecrets.hash(secret),
                registration.redirectUris(), registration.allowedScopes(), GRANT_TYPES));
        Agent fresh = new Agent(clientId, registration.owner().orElseThrow(), name, registration.allowedScopes(),
                registration.riskyScopes(), registration.expiry().orElseThrow(), now);
        fresh.allowResources(registration.allowedResources());
        Agent agent = agents.saveAndFlush(fresh);
        audit.record(AuditEvent.of(AuditEventType.AGENT_REGISTERED)
                .withUser(admin.getId())
                .withAgent(agent.getId(), clientId)
                .withScopes(agent.getAllowedScopes())
                .withIp(ip)
                .withDetails(Map.of("name", name, "risky_scopes", agent.getRiskyScopes(),
                        "expires_at", agent.getExpiresAt().toString())));
        LOG.info("Admin {} registered agent {} (client {})", admin.getId(), agent.getId(), clientId);
        return new Registered(view(agent, users.findById(agent.getOwnerUserId()), clients.findById(clientId)),
                secret);
    }

    /** Every agent, newest first. */
    @Transactional(readOnly = true)
    public List<AgentView> list() {
        return views(agents.findAll(NEWEST_FIRST));
    }

    /** The agents this account answers for, newest first. */
    @Transactional(readOnly = true)
    public List<AgentView> listOwnedBy(UUID ownerUserId) {
        return views(agents.findByOwnerUserId(ownerUserId, NEWEST_FIRST));
    }

    private List<AgentView> views(List<Agent> all) {
        Map<UUID, User> owners = users.findAllById(all.stream().map(Agent::getOwnerUserId).distinct().toList())
                .stream().collect(Collectors.toMap(User::getId, Function.identity()));
        Map<String, Client> agentClients = clients.findAllById(all.stream().map(Agent::getClientId).toList())
                .stream().collect(Collectors.toMap(Client::getId, Function.identity()));
        return all.stream().map(agent -> view(agent, Optional.ofNullable(owners.get(agent.getOwnerUserId())),
                Optional.ofNullable(agentClients.get(agent.getClientId())))).toList();
    }

    @Transactional(readOnly = true)
    public Optional<AgentView> get(UUID id) {
        return agents.findById(id).map(agent -> view(agent, users.findById(agent.getOwnerUserId()),
                clients.findById(agent.getClientId())));
    }

    /**
     * The kill switch (ADR 0008): the agent stops, and no token or approval it has now ever works again. Suspending a
     * suspended agent changes nothing.
     *
     * @param reason why, for the audit log; see {@link AgentRules#reasonProblem}
     */
    @Transactional
    public Outcome suspend(User admin, UUID id, String reason, String ip) {
        AgentRules.reasonProblem(reason).ifPresent(problem -> {
            throw new IllegalArgumentException("Reason: " + problem);
        });
        Optional<Agent> found = agents.findByIdForUpdate(id);
        if (found.isEmpty()) {
            return Outcome.NOT_FOUND;
        }
        Agent agent = found.get();
        if (agent.getStatus() == AgentStatus.REVOKED) {
            return Outcome.REVOKED;
        }
        if (agent.getStatus() == AgentStatus.SUSPENDED) {
            return Outcome.DONE;
        }
        agent.suspend();
        audit.record(event(AuditEventType.AGENT_SUSPENDED, admin, agent, ip)
                .withDetails(Map.of("reason", reason.strip())));
        LOG.info("Admin {} suspended agent {}", admin.getId(), id);
        return Outcome.DONE;
    }

    @Transactional
    public Outcome activate(User admin, UUID id, String ip) {
        Optional<Agent> found = agents.findByIdForUpdate(id);
        if (found.isEmpty()) {
            return Outcome.NOT_FOUND;
        }
        Agent agent = found.get();
        if (agent.getStatus() == AgentStatus.REVOKED) {
            return Outcome.REVOKED;
        }
        if (!agent.getExpiresAt().isAfter(clock.instant())) {
            // Its permission has ended; register it again with a new end date.
            return Outcome.EXPIRED;
        }
        agent.activate();
        audit.record(event(AuditEventType.AGENT_ACTIVATED, admin, agent, ip));
        LOG.info("Admin {} activated agent {}", admin.getId(), id);
        return Outcome.DONE;
    }

    /** A new secret for the agent's client; the old one stops working at once. Empty for an unknown agent. */
    @Transactional
    public Optional<String> rotateSecret(User admin, UUID id, String ip) {
        return agents.findById(id).flatMap(agent -> clients.findById(agent.getClientId()).map(client -> {
            String secret = Secrets.random();
            client.replaceSecretHash(ClientSecrets.hash(secret));
            audit.record(event(AuditEventType.AGENT_SECRET_ROTATED, admin, agent, ip));
            LOG.info("Admin {} rotated the secret of agent {}", admin.getId(), id);
            return secret;
        }));
    }

    /**
     * Deletes the agent's client; the database cascade removes the agent and every consent users gave it. The audit
     * row stays (audit_events has no foreign key to agents).
     */
    @Transactional
    public Outcome delete(User admin, UUID id, String ip) {
        Optional<Agent> found = agents.findById(id);
        if (found.isEmpty()) {
            return Outcome.NOT_FOUND;
        }
        Agent agent = found.get();
        audit.record(event(AuditEventType.AGENT_DELETED, admin, agent, ip)
                .withDetails(Map.of("name", agent.getName())));
        // The cascade deletes the consents; their tokens must stop at once too.
        revocations.closeAfterCommit(consents.findOpenByAgent(agent.getId()).stream()
                .collect(Collectors.toMap(Consent::getId, Consent::getExpiresAt)));
        clients.deleteById(agent.getClientId());
        clients.flush();
        LOG.info("Admin {} deleted agent {} (client {})", admin.getId(), id, agent.getClientId());
        return Outcome.DONE;
    }

    private AuditEvent event(AuditEventType type, User admin, Agent agent, String ip) {
        return AuditEvent.of(type).withUser(admin.getId()).withAgent(agent.getId(), agent.getClientId()).withIp(ip);
    }

    private AgentView view(Agent agent, Optional<User> owner, Optional<Client> client) {
        return new AgentView(agent.getId(), agent.getName(), agent.getClientId(), agent.getOwnerUserId(),
                owner.map(User::getEmail).orElse(null), agent.getAllowedScopes(), agent.getRiskyScopes(),
                agent.getAllowedResources(), client.map(Client::getRedirectUris).orElse(List.of()),
                agent.getExpiresAt(), agent.statusAt(clock.instant()), agent.getCreatedAt());
    }

    /** {@code agent-<name>-<4 random base32 letters>}, unique among all clients. */
    private String newClientId(String name) {
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.length() > SLUG_LENGTH) {
            slug = slug.substring(0, SLUG_LENGTH).replaceAll("-+$", "");
        }
        String base = ClientRules.AGENT_ID_PREFIX + (slug.isEmpty() ? "x" : slug) + "-";
        List<String> tried = new ArrayList<>();
        for (int attempt = 0; attempt < ID_ATTEMPTS; attempt++) {
            StringBuilder id = new StringBuilder(base);
            for (int i = 0; i < 4; i++) {
                id.append(BASE32[random.nextInt(BASE32.length)]);
            }
            if (!clients.existsById(id.toString())) {
                return id.toString();
            }
            tried.add(id.toString());
        }
        throw new IllegalStateException("No free client id after " + tried.size() + " tries");
    }

    /**
     * An agent as the console shows it. Never the secret or its hash.
     *
     * @param ownerEmail       {@code null} if the owner's account no longer exists
     * @param allowedResources the APIs it may get delegated tokens for
     * @param status           {@code active}, {@code suspended}, {@code revoked} or {@code expired}
     */
    public record AgentView(UUID id, String name, String clientId, UUID ownerUserId, String ownerEmail,
            List<String> allowedScopes, List<String> riskyScopes, List<String> allowedResources,
            List<String> redirectUris, Instant expiresAt, String status, Instant createdAt) {
    }

    /**
     * The answer to registering an agent.
     *
     * @param clientSecret shown once
     */
    public record Registered(AgentView agent, String clientSecret) {

        @Override
        public String toString() {
            return "Registered[" + agent.clientId() + "]";
        }
    }
}
