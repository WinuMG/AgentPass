package lk.agentpass.policy;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.User;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.config.ResourceServers.Action;
import lk.agentpass.web.PlainText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and changes policies. A change and its audit row are saved in one transaction, and the row holds everything the
 * policy said before and says now.
 */
@Service
public class PolicyService {

    static final int MAX_NAME_LENGTH = 120;
    static final int MAX_AGENTS = 200;

    private static final Logger LOG = LoggerFactory.getLogger(PolicyService.class);

    /** What happened to a change. */
    public enum Outcome {
        DONE, NOT_FOUND,
        /** Somebody else changed the policy since it was read. */
        OUTDATED
    }

    private final PolicyStore store;
    private final ResourceServers resources;
    private final AuditService audit;

    PolicyService(PolicyStore store, ResourceServers resources, AuditService audit) {
        this.store = store;
        this.resources = resources;
        this.audit = audit;
    }

    /** What counts for this agent at this moment, read from the database every time. */
    public List<AppliedPolicy> inForceFor(UUID agentId) {
        return store.inForceFor(agentId);
    }

    /** The policies for one agent, also the switched off ones; they do not name the other agents they are for. */
    public List<Policy> forAgent(UUID agentId) {
        return store.forAgent(agentId);
    }

    /** Every policy, newest first. */
    @Transactional(readOnly = true)
    public List<Policy> all() {
        return store.all();
    }

    @Transactional(readOnly = true)
    public Optional<Policy> find(UUID id) {
        return store.find(id);
    }

    /** The problems with a draft, by field; empty when it can be saved. */
    @Transactional(readOnly = true)
    public Map<String, String> check(PolicyDraft draft) {
        Map<String, String> problems = new LinkedHashMap<>();
        if (draft.name() == null || PlainText.check(draft.name(), MAX_NAME_LENGTH).isEmpty()) {
            problems.put("name", "Give it a name of 1 to " + MAX_NAME_LENGTH
                    + " letters, digits, spaces and simple punctuation");
        }
        if (draft.enabled() == null) {
            problems.put("enabled", "Say whether it is switched on");
        }
        problems.putAll(subjectProblems(draft));
        Optional<PolicyType> type = PolicyType.of(draft.type());
        if (type.isEmpty()) {
            problems.put("type", "Choose a kind of policy");
            return problems;
        }
        switch (PolicyConfig.read(type.get(), draft.config())) {
            case PolicyConfig.Read.Invalid invalid -> problems.putAll(invalid.problems());
            case PolicyConfig.Read.Valid valid -> problems.putAll(unknownNames(valid.rule()));
        }
        return problems;
    }

    private Map<String, String> subjectProblems(PolicyDraft draft) {
        List<UUID> agents = draft.agentIds();
        if (draft.appliesToAll() == null || agents == null) {
            return Map.of("agentIds", "Choose the agents this is for");
        }
        if (draft.appliesToAll() && !agents.isEmpty()) {
            return Map.of("agentIds", "Choose agents or every agent, not both");
        }
        if (agents.size() > MAX_AGENTS || agents.stream().anyMatch(Objects::isNull)
                || new HashSet<>(agents).size() != agents.size()) {
            return Map.of("agentIds", "Choose at most " + MAX_AGENTS + " different agents");
        }
        return !agents.isEmpty() && store.existingAgents(agents).size() != agents.size()
                ? Map.of("agentIds", "One of these agents no longer exists") : Map.of();
    }

    /** A name nobody uses would make a rule that never does anything, without anyone noticing. */
    private Map<String, String> unknownNames(PolicyRule rule) {
        Set<String> scopes = resources.resources().stream().flatMap(api -> api.scopes().stream())
                .collect(Collectors.toSet());
        Set<String> actions = resources.resources().stream().flatMap(api -> api.actions().stream())
                .map(Action::name).collect(Collectors.toSet());
        return switch (rule) {
            case ScopeRestriction restriction when !scopes.containsAll(restriction.scopes()) ->
                    Map.of("scopes", "One of these permissions does not exist");
            case TimeWindow window when !actions.containsAll(window.actions()) ->
                    Map.of("actions", "One of these actions does not exist");
            case ActionApproval approval when !actions.containsAll(approval.actions()) ->
                    Map.of("actions", "One of these actions does not exist");
            case ScopeRestriction restriction -> Map.of();
            case TimeWindow window -> Map.of();
            case ActionApproval approval -> Map.of();
            case UnreadableRule unreadable -> Map.of("config", "The settings cannot be read");
        };
    }

    /** @throws IllegalArgumentException when the draft is not valid (call {@link #check} first) */
    @Transactional
    public Policy create(User admin, PolicyDraft draft, String ip) {
        requireValid(draft);
        Policy created = store.find(store.insert(draft, admin.getId())).orElseThrow();
        audit.record(event(AuditEventType.POLICY_CREATED, admin, ip)
                .withDetails(Map.of("policy_id", created.id().toString(), "after", content(created))));
        LOG.info("Admin {} created policy {}", admin.getId(), created.id());
        return created;
    }

    /**
     * Changes a policy; its type stays.
     *
     * @param version the version the admin saw; when it is no longer the newest, nothing changes
     * @throws IllegalArgumentException when the draft is not valid (call {@link #check} first) or has another type
     */
    @Transactional
    public Outcome change(User admin, UUID id, long version, PolicyDraft draft, String ip) {
        requireValid(draft);
        Optional<Policy> found = store.findForUpdate(id);
        if (found.isEmpty()) {
            return Outcome.NOT_FOUND;
        }
        Policy before = found.get();
        if (!before.type().name().equals(draft.type())) {
            throw new IllegalArgumentException("A policy keeps its type");
        }
        if (before.version() != version) {
            return Outcome.OUTDATED;
        }
        store.update(id, draft);
        audit.record(event(AuditEventType.POLICY_CHANGED, admin, ip).withDetails(Map.of("policy_id", id.toString(),
                "before", content(before), "after", content(store.find(id).orElseThrow()))));
        LOG.info("Admin {} changed policy {}", admin.getId(), id);
        return Outcome.DONE;
    }

    /** Ends a policy for good. It stays in the database, because the audit log names it. */
    @Transactional
    public Outcome retire(User admin, UUID id, String ip) {
        Optional<Policy> found = store.findForUpdate(id);
        if (found.isEmpty()) {
            return Outcome.NOT_FOUND;
        }
        store.retire(id);
        audit.record(event(AuditEventType.POLICY_RETIRED, admin, ip)
                .withDetails(Map.of("policy_id", id.toString(), "before", content(found.get()))));
        LOG.info("Admin {} retired policy {}", admin.getId(), id);
        return Outcome.DONE;
    }

    private void requireValid(PolicyDraft draft) {
        Map<String, String> problems = check(draft);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("Invalid policy: " + problems.keySet());
        }
    }

    private static AuditEvent event(AuditEventType type, User admin, String ip) {
        return AuditEvent.of(type).withUser(admin.getId()).withIp(ip);
    }

    private static Map<String, Object> content(Policy policy) {
        return Map.of("name", policy.name(), "type", policy.type().name(), "config", policy.config(),
                "applies_to_all", policy.appliesToAll(), "enabled", policy.enabled(),
                "agent_ids", policy.agents().stream().map(agent -> agent.id().toString()).toList());
    }
}
