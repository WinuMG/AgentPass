package lk.agentpass.admin;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.admission.AgentCallCounter;
import lk.agentpass.agents.AgentQuota;
import lk.agentpass.agents.AgentQuotas;
import lk.agentpass.agents.AgentRules;
import lk.agentpass.agents.AgentRules.Registration;
import lk.agentpass.agents.AgentService.AgentView;
import lk.agentpass.agents.AgentService.Outcome;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.agents.AgentService;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.policy.PolicyService;
import lk.agentpass.roles.Permission;
import lk.agentpass.web.ApiProblems;
import lk.agentpass.web.FixedWindowCounter.Window;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * AI agents in the admin console (FR-10). {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/agents/options}: the scopes an agent can have, and which of them can be risky.</li>
 *   <li>{@code GET /admin/api/agents}: every agent with its owner and status; a developer gets only the agents they
 *       own. Never a secret or its hash.</li>
 *   <li>{@code GET /admin/api/agents/{id}}: one agent, the policies for it and its limit. Somebody else's agent is
 *       404 to a developer, exactly like one that does not exist.</li>
 *   <li>{@code POST /admin/api/agents}: 201 {@code {agent, clientSecret}}; the secret is shown only here.</li>
 *   <li>{@code POST /admin/api/agents/{id}/suspend} with {@code {reason}}, {@code .../activate}: 204; 409
 *       {@code agent_expired}, {@code agent_revoked}. Everything the agent held before a suspension stays dead.</li>
 *   <li>{@code POST /admin/api/agents/{id}/secret}: a new secret, shown once; the old one stops working.</li>
 *   <li>{@code PUT /admin/api/agents/{id}/limit} with {@code {enabled, perMinute, version}}: 200 and the new limit; 409
 *       {@code limit_changed} when somebody else saved another one. It counts for the next call.</li>
 *   <li>{@code DELETE /admin/api/agents/{id}}: the agent, its client and every consent users gave it.</li>
 * </ul>
 * Answers that carry a secret are {@code Cache-Control: no-store}.
 */
@RestController
public class AdminAgentController {

    private final AgentService service;

    private final ResourceServers resources;
    private final PolicyService policies;
    private final AgentQuotas quotas;
    private final AgentCallCounter calls;
    private final Clock clock;

    public AdminAgentController(AgentService service, ResourceServers resources, PolicyService policies,
            AgentQuotas quotas, AgentCallCounter calls, Clock clock) {
        this.policies = policies;
        this.quotas = quotas;
        this.calls = calls;
        this.clock = clock;
        this.service = service;
        this.resources = resources;
    }

    @GetMapping("/admin/api/agents/options")
    @RequiresPermission(Permission.AGENTS_REGISTER)
    Options options() {
        return new Options(ScopeDescriptions.supported().stream()
                .map(scope -> new ScopeOption(scope, ScopeDescriptions.describe(scope),
                        ScopeDescriptions.USER_ONLY.contains(scope), !ScopeDescriptions.USER_ONLY.contains(scope),
                        AgentRules.ALWAYS_RISKY.contains(scope)))
                .toList(),
                resources.resources().stream().map(api -> new ResourceOption(api.uri(), api.name(), api.scopes()))
                        .toList());
    }

    @GetMapping("/admin/api/agents")
    @RequiresPermission(Permission.AGENTS_READ)
    List<AgentView> list(HttpServletRequest request) {
        ConsoleUser caller = AdminGuard.currentUser(request);
        return caller.may(Permission.AGENTS_READ_ANY) ? service.list() : service.listOwnedBy(caller.id());
    }

    @GetMapping("/admin/api/agents/{id}")
    @RequiresPermission(Permission.AGENTS_READ)
    ResponseEntity<?> one(@PathVariable UUID id, HttpServletRequest request) {
        ConsoleUser caller = AdminGuard.currentUser(request);
        Optional<AgentView> agent = service.get(id)
                .filter(found -> caller.may(Permission.AGENTS_READ_ANY) || caller.id().equals(found.ownerUserId()));
        return agent.isPresent() ? ResponseEntity.ok(detail(agent.get())) : answer(Outcome.NOT_FOUND);
    }

    private AgentDetail detail(AgentView agent) {
        return new AgentDetail(agent, policies.forAgent(agent.id()).stream()
                .map(policy -> new AgentPolicy(policy.id(), policy.name(), policy.type().name(), policy.config(),
                        policy.appliesToAll(), policy.enabled(), policy.readable()))
                .toList(), limit(agent.id()));
    }

    private AgentLimit limit(UUID agentId) {
        AgentQuota quota = quotas.of(agentId);
        Window minute = calls.current(agentId);
        return new AgentLimit(quota.enabled(), quota.perMinute(), quota.version(), minute.count(),
                minute.timeLeft().isZero() ? null : clock.instant().plus(minute.timeLeft()));
    }

    @PutMapping("/admin/api/agents/{id}/limit")
    @RequiresPermission(Permission.POLICIES_MANAGE)
    ResponseEntity<?> changeLimit(@PathVariable UUID id, @RequestBody LimitChange body, HttpServletRequest request) {
        Map<String, String> problems = new LinkedHashMap<>();
        if (body.enabled() == null) {
            problems.put("enabled", "Say whether there is a limit");
        }
        if (body.perMinute() == null || !AgentQuota.isValid(body.perMinute())) {
            problems.put("perMinute", "Give a whole number from " + AgentQuota.MIN + " to " + AgentQuota.MAX);
        }
        if (body.version() == null) {
            problems.put("version", "Say which version this change is based on");
        }
        if (!problems.isEmpty()) {
            return ApiProblems.validation(problems);
        }
        return switch (quotas.change(AdminGuard.currentAdmin(request), id, body.enabled(), body.perMinute(),
                body.version(), request.getRemoteAddr())) {
            case DONE -> ResponseEntity.ok(limit(id));
            case NOT_FOUND -> answer(Outcome.NOT_FOUND);
            case OUTDATED -> ApiProblems.problem(HttpStatus.CONFLICT, "limit_changed",
                    "Somebody else changed this limit. Look at the newest one first");
        };
    }

    @PostMapping("/admin/api/agents")
    @RequiresPermission(Permission.AGENTS_REGISTER)
    ResponseEntity<?> register(@RequestBody Registration body, HttpServletRequest request) {
        Map<String, String> errors = new LinkedHashMap<>(service.check(body));
        ConsoleUser caller = AdminGuard.currentUser(request);
        if (!caller.may(Permission.AGENTS_REGISTER_ANY) && !caller.id().toString().equals(body.ownerUserId())) {
            // Instead of any other problem with the owner, which would tell whether that account exists.
            errors.put("ownerUserId", "You can only register agents that you own yourself");
        }
        if (!errors.isEmpty()) {
            return ApiProblems.validation(errors);
        }
        Registered registered = service.register(AdminGuard.currentAdmin(request), body, request.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(new SecretView(registered.agent(), registered.clientSecret()));
    }

    @PostMapping("/admin/api/agents/{id}/suspend")
    @RequiresPermission(Permission.AGENTS_MANAGE)
    ResponseEntity<?> suspend(@PathVariable UUID id, @RequestBody(required = false) Suspension body,
            HttpServletRequest request) {
        String reason = body == null ? null : body.reason();
        Optional<String> problem = AgentRules.reasonProblem(reason);
        if (problem.isPresent()) {
            return ApiProblems.validation(Map.of("reason", problem.get()));
        }
        return answer(service.suspend(AdminGuard.currentAdmin(request), id, reason, request.getRemoteAddr()));
    }

    @PostMapping("/admin/api/agents/{id}/activate")
    @RequiresPermission(Permission.AGENTS_MANAGE)
    ResponseEntity<?> activate(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.activate(AdminGuard.currentAdmin(request), id, request.getRemoteAddr()));
    }

    @PostMapping("/admin/api/agents/{id}/secret")
    @RequiresPermission(Permission.AGENTS_MANAGE)
    ResponseEntity<?> rotateSecret(@PathVariable UUID id, HttpServletRequest request) {
        Optional<String> secret = service.rotateSecret(AdminGuard.currentAdmin(request), id, request.getRemoteAddr());
        if (secret.isEmpty()) {
            return answer(Outcome.NOT_FOUND);
        }
        AgentView agent = service.get(id).orElseThrow();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SecretView(agent, secret.get()));
    }

    @DeleteMapping("/admin/api/agents/{id}")
    @RequiresPermission(Permission.AGENTS_MANAGE)
    ResponseEntity<?> delete(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.delete(AdminGuard.currentAdmin(request), id, request.getRemoteAddr()));
    }

    private static ResponseEntity<?> answer(Outcome outcome) {
        return switch (outcome) {
            case DONE -> ResponseEntity.noContent().build();
            case NOT_FOUND -> ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such agent");
            case REVOKED -> ApiProblems.problem(HttpStatus.CONFLICT, "agent_revoked",
                    "This agent was revoked for good; register a new one");
            case EXPIRED -> ApiProblems.problem(HttpStatus.CONFLICT, "agent_expired",
                    "This agent's permission has ended; register it again with a new end date");
        };
    }

    /** An agent, all its fields, with what else its page shows. */
    record AgentDetail(@JsonUnwrapped AgentView agent, List<AgentPolicy> policies, AgentLimit limit) {
    }

    /**
     * @param enabled  false when this agent has no limit
     * @param used     the calls it tried in the minute that is running, also refused ones
     * @param resetsAt when that minute ends; {@code null} when none is running
     */
    record AgentLimit(boolean enabled, int perMinute, long version, long used, Instant resetsAt) {
    }

    /** @param version the version this change is based on */
    record LimitChange(Boolean enabled, Integer perMinute, Long version) {
    }

    /** A policy as the agent's owner may see it too: not the other agents it is for. */
    record AgentPolicy(UUID id, String name, String type, JsonNode config, boolean appliesToAll, boolean enabled,
            boolean readable) {
    }

    /** @param reason why the agent is stopped; kept in the audit log */
    record Suspension(String reason) {
    }

    /**
     * What the "New agent" form can offer.
     *
     * @param resources the APIs AgentPass knows ({@code agentpass.resources}); an agent's APIs must be among them
     */
    record Options(List<ScopeOption> scopes, List<ResourceOption> resources) {
    }

    record ResourceOption(String uri, String name, List<String> scopes) {
    }

    /**
     * One scope for the agent form.
     *
     * @param userOnly   means "a person logged in" (openid, profile, email)
     * @param canBeRisky an action the user can be asked to approve one by one; never a user-only scope
     * @param alwaysRisky the user approves every single use, so it cannot be registered without being risky
     */
    record ScopeOption(String name, String description, boolean userOnly, boolean canBeRisky, boolean alwaysRisky) {
    }

    /** The answer to register / rotate: the secret, the only time anyone sees it. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SecretView(AgentView agent, String clientSecret) {

        @Override
        public String toString() {
            return "SecretView[" + agent.clientId() + "]";
        }
    }
}
