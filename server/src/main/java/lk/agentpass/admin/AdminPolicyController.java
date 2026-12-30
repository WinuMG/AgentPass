package lk.agentpass.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.policy.ActionApproval;
import lk.agentpass.policy.Policy;
import lk.agentpass.policy.Policy.Subject;
import lk.agentpass.policy.PolicyDraft;
import lk.agentpass.policy.PolicyService;
import lk.agentpass.policy.PolicyService.Outcome;
import lk.agentpass.roles.Permission;
import lk.agentpass.web.ApiProblems;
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
 * Policies in the console (ADR 0007, second part). {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/policies}, {@code .../{id}}: every policy that is not retired, newest first.</li>
 *   <li>{@code GET /admin/api/policies/options}: the actions and permissions a policy can name.</li>
 *   <li>{@code POST /admin/api/policies}: 201 and the new policy.</li>
 *   <li>{@code PUT /admin/api/policies/{id}}: the whole policy with the {@code version} the admin saw. 409
 *       {@code policy_changed} when somebody else saved a newer one. The type cannot change.</li>
 *   <li>{@code DELETE /admin/api/policies/{id}}: 204; ends it for good. It is kept for the audit log.</li>
 * </ul>
 * Every change counts for the next tool call.
 */
@RestController
public class AdminPolicyController {

    private final PolicyService policies;
    private final ResourceServers resources;

    public AdminPolicyController(PolicyService policies, ResourceServers resources) {
        this.policies = policies;
        this.resources = resources;
    }

    @GetMapping("/admin/api/policies")
    @RequiresPermission(Permission.POLICIES_READ)
    List<PolicyView> list() {
        return policies.all().stream().map(PolicyView::of).toList();
    }

    @GetMapping("/admin/api/policies/options")
    @RequiresPermission(Permission.POLICIES_READ)
    Options options() {
        return new Options(
                resources.resources().stream().flatMap(api -> api.actions().stream())
                        .map(action -> new ActionOption(action.name(), action.scope(),
                                ActionApproval.SUPPORTED.contains(action.name())))
                        .toList(),
                resources.resources().stream().flatMap(api -> api.scopes().stream()).distinct()
                        .map(scope -> new ScopeOption(scope, ScopeDescriptions.describe(scope))).toList());
    }

    @GetMapping("/admin/api/policies/{id}")
    @RequiresPermission(Permission.POLICIES_READ)
    ResponseEntity<?> one(@PathVariable UUID id) {
        Optional<Policy> policy = policies.find(id);
        return policy.isPresent() ? ResponseEntity.ok(PolicyView.of(policy.get())) : answer(Outcome.NOT_FOUND);
    }

    @PostMapping("/admin/api/policies")
    @RequiresPermission(Permission.POLICIES_MANAGE)
    ResponseEntity<?> create(@RequestBody PolicyDraft body, HttpServletRequest request) {
        Map<String, String> problems = policies.check(body);
        if (!problems.isEmpty()) {
            return ApiProblems.validation(problems);
        }
        Policy created = policies.create(AdminGuard.currentAdmin(request), body, request.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED).body(PolicyView.of(created));
    }

    @PutMapping("/admin/api/policies/{id}")
    @RequiresPermission(Permission.POLICIES_MANAGE)
    ResponseEntity<?> change(@PathVariable UUID id, @RequestBody Change body, HttpServletRequest request) {
        Optional<Policy> current = policies.find(id);
        if (current.isEmpty()) {
            return answer(Outcome.NOT_FOUND);
        }
        PolicyDraft draft = body.draft();
        Map<String, String> problems = new LinkedHashMap<>(policies.check(draft));
        if (!current.get().type().name().equals(draft.type())) {
            problems.put("type", "A policy keeps its kind; make a new one instead");
        }
        if (body.version() == null) {
            problems.put("version", "Say which version this change is based on");
        }
        if (!problems.isEmpty()) {
            return ApiProblems.validation(problems);
        }
        Outcome outcome = policies.change(AdminGuard.currentAdmin(request), id, body.version(), draft,
                request.getRemoteAddr());
        return outcome == Outcome.DONE ? one(id) : answer(outcome);
    }

    @DeleteMapping("/admin/api/policies/{id}")
    @RequiresPermission(Permission.POLICIES_MANAGE)
    ResponseEntity<?> retire(@PathVariable UUID id, HttpServletRequest request) {
        return answer(policies.retire(AdminGuard.currentAdmin(request), id, request.getRemoteAddr()));
    }

    private static ResponseEntity<?> answer(Outcome outcome) {
        return switch (outcome) {
            case DONE -> ResponseEntity.noContent().build();
            case NOT_FOUND -> ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such policy");
            case OUTDATED -> ApiProblems.problem(HttpStatus.CONFLICT, "policy_changed",
                    "Somebody else changed this policy. Open it again to see the newest version");
        };
    }

    /** A whole policy, and the version it is based on. */
    record Change(String name, String type, JsonNode config, Boolean appliesToAll, List<UUID> agentIds,
            Boolean enabled, Long version) {

        PolicyDraft draft() {
            return new PolicyDraft(name, type, config, appliesToAll, agentIds, enabled);
        }
    }

    /** What the policy form can offer. */
    record Options(List<ActionOption> actions, List<ScopeOption> scopes) {
    }

    /** @param canAskApproval whether a policy can ask a person to approve it */
    record ActionOption(String name, String scope, boolean canAskApproval) {
    }

    record ScopeOption(String name, String description) {
    }

    /** @param readable false when the saved settings make no sense: the policy then refuses everything */
    record PolicyView(UUID id, String name, String type, JsonNode config, boolean appliesToAll, List<Subject> agents,
            boolean enabled, boolean readable, long version, Instant createdAt, Instant updatedAt) {

        static PolicyView of(Policy policy) {
            return new PolicyView(policy.id(), policy.name(), policy.type().name(), policy.config(),
                    policy.appliesToAll(), policy.agents(), policy.enabled(), policy.readable(), policy.version(),
                    policy.createdAt(), policy.updatedAt());
        }
    }
}
