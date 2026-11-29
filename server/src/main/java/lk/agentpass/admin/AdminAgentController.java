package lk.agentpass.admin;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.agents.AgentRules.Registration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.AgentView;
import lk.agentpass.agents.AgentService.Outcome;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI agents in the admin console (FR-10). {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/agents/options}: the scopes an agent can have, and which of them can be risky.</li>
 *   <li>{@code GET /admin/api/agents}: every agent with its owner and status. Never a secret or its hash.</li>
 *   <li>{@code POST /admin/api/agents}: 201 {@code {agent, clientSecret}}; the secret is shown only here.</li>
 *   <li>{@code POST /admin/api/agents/{id}/suspend}, {@code .../activate}: 204; 409 {@code agent_expired},
 *       {@code agent_revoked}.</li>
 *   <li>{@code POST /admin/api/agents/{id}/secret}: a new secret, shown once; the old one stops working.</li>
 *   <li>{@code DELETE /admin/api/agents/{id}}: the agent, its client and every consent users gave it.</li>
 * </ul>
 * Answers that carry a secret are {@code Cache-Control: no-store}.
 */
@RestController
public class AdminAgentController {

    private final AgentService service;

    private final ResourceServers resources;

    public AdminAgentController(AgentService service, ResourceServers resources) {
        this.service = service;
        this.resources = resources;
    }

    @GetMapping("/admin/api/agents/options")
    Options options() {
        return new Options(ScopeDescriptions.supported().stream()
                .map(scope -> new ScopeOption(scope, ScopeDescriptions.describe(scope),
                        ScopeDescriptions.USER_ONLY.contains(scope), !ScopeDescriptions.USER_ONLY.contains(scope)))
                .toList(),
                resources.resources().stream().map(api -> new ResourceOption(api.uri(), api.name(), api.scopes()))
                        .toList());
    }

    @GetMapping("/admin/api/agents")
    List<AgentView> list() {
        return service.list();
    }

    @PostMapping("/admin/api/agents")
    ResponseEntity<?> register(@RequestBody Registration body, HttpServletRequest request) {
        Map<String, String> errors = service.check(body);
        if (!errors.isEmpty()) {
            return ApiProblems.validation(errors);
        }
        Registered registered = service.register(AdminGuard.currentAdmin(request), body, request.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(new SecretView(registered.agent(), registered.clientSecret()));
    }

    @PostMapping("/admin/api/agents/{id}/suspend")
    ResponseEntity<?> suspend(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.suspend(AdminGuard.currentAdmin(request), id, request.getRemoteAddr()));
    }

    @PostMapping("/admin/api/agents/{id}/activate")
    ResponseEntity<?> activate(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.activate(AdminGuard.currentAdmin(request), id, request.getRemoteAddr()));
    }

    @PostMapping("/admin/api/agents/{id}/secret")
    ResponseEntity<?> rotateSecret(@PathVariable UUID id, HttpServletRequest request) {
        Optional<String> secret = service.rotateSecret(AdminGuard.currentAdmin(request), id, request.getRemoteAddr());
        if (secret.isEmpty()) {
            return answer(Outcome.NOT_FOUND);
        }
        AgentView agent = service.get(id).orElseThrow();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SecretView(agent, secret.get()));
    }

    @DeleteMapping("/admin/api/agents/{id}")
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

    /** The scopes for the agent form. */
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
     */
    record ScopeOption(String name, String description, boolean userOnly, boolean canBeRisky) {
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
