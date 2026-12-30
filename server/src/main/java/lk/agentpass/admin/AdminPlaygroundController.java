package lk.agentpass.admin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.admission.ToolRules.Ruling;
import lk.agentpass.admission.ToolSimulator;
import lk.agentpass.policy.Policy;
import lk.agentpass.policy.PolicyService;
import lk.agentpass.roles.Permission;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /admin/api/policies/simulate} with {@code {agentId, action, at}}: what AgentPass would decide, and which
 * policy decides it. Nothing happens. Without {@code at} it is about this moment.
 */
@RestController
public class AdminPlaygroundController {

    /** Far enough for "next Sunday evening". */
    private static final Duration FARTHEST = Duration.ofDays(366);

    private final ToolSimulator simulator;
    private final PolicyService policies;
    private final Clock clock;

    public AdminPlaygroundController(ToolSimulator simulator, PolicyService policies, Clock clock) {
        this.simulator = simulator;
        this.policies = policies;
        this.clock = clock;
    }

    @PostMapping("/admin/api/policies/simulate")
    @RequiresPermission(Permission.POLICIES_READ)
    ResponseEntity<?> simulate(@RequestBody Question body) {
        QueryValues values = new QueryValues();
        Map<String, String> problems = values.problems();
        if (body.agentId() == null) {
            problems.put("agentId", "Choose an agent");
        }
        if (body.action() == null || !simulator.knows(body.action())) {
            problems.put("action", "Choose an action");
        }
        Instant now = clock.instant();
        Instant at = body.at() == null ? now : values.instant(body.at(), "at");
        if (at != null && Duration.between(now, at).abs().compareTo(FARTHEST) > 0) {
            problems.put("at", "Choose a time within a year from now");
        } else if (at == null) {
            problems.putIfAbsent("at", "Choose a time");
        }
        if (!problems.isEmpty()) {
            return ApiProblems.validation(problems);
        }
        Optional<Ruling> ruling = simulator.simulate(body.agentId(), body.action(), at);
        if (ruling.isEmpty()) {
            return ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such agent");
        }
        UUID policyId = ruling.get().policyId();
        // Ended in the meantime: then the decision still names it, without a link.
        Optional<Policy> policy = policyId == null ? Optional.empty() : policies.find(policyId);
        return ResponseEntity.ok(new Answer(ruling.get().outcome().value(), ruling.get().reasonCode(), at,
                policy.map(found -> new DecidingPolicy(found.id(), found.name())).orElse(null)));
    }

    /** @param at an ISO-8601 instant */
    record Question(UUID agentId, String action, String at) {
    }

    /**
     * @param decision {@code allowed}, {@code denied} or {@code approval_required}
     * @param policy   the policy that decided; {@code null} when it was something else
     */
    record Answer(String decision, String reasonCode, Instant at, DecidingPolicy policy) {
    }

    record DecidingPolicy(UUID id, String name) {
    }
}
