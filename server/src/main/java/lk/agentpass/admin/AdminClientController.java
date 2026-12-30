package lk.agentpass.admin;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.agentpass.admin.AdminClientService.ClientView;
import lk.agentpass.admin.AdminClientService.Created;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.GrantTypes;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.roles.Permission;
import lk.agentpass.web.ApiProblems;
import org.springframework.dao.DataIntegrityViolationException;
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

/**
 * Apps (OAuth clients) in the admin console (FR-09). {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/clients/options}: the scopes and grant types an app can have, for the form.</li>
 *   <li>{@code GET /admin/api/clients}, {@code GET /admin/api/clients/{id}}: never a secret or its hash.</li>
 *   <li>{@code POST /admin/api/clients}: 201 {@code {client, clientSecret}}; the secret is shown only here.</li>
 *   <li>{@code PUT /admin/api/clients/{id}}: name, redirect URIs, scopes, grant types and "Require PKCE" (not id
 *       or type).</li>
 *   <li>{@code POST /admin/api/clients/{id}/secret}: a new secret; the old one stops working.</li>
 *   <li>{@code DELETE /admin/api/clients/{id}}: the app stops working; its refresh tokens and consents go too.</li>
 * </ul>
 * An AI agent's client is listed ({@code "agent": true}) but changed only through {@link AdminAgentController}:
 * PUT, rotate and DELETE here answer 409 {@code agent_client}.
 * Answers that carry a secret are {@code Cache-Control: no-store}, so no cache or proxy keeps a copy.
 */
@RestController
public class AdminClientController {

    private final AdminClientService service;

    public AdminClientController(AdminClientService service) {
        this.service = service;
    }

    @GetMapping("/admin/api/clients/options")
    @RequiresPermission(Permission.APPS_READ)
    Options options() {
        List<ScopeOption> scopes = ScopeDescriptions.supported().stream()
                .map(scope -> new ScopeOption(scope, ScopeDescriptions.describe(scope),
                        ScopeDescriptions.USER_ONLY.contains(scope)))
                .toList();
        return new Options(scopes, GrantTypes.APP_GRANTS);
    }

    @GetMapping("/admin/api/clients")
    @RequiresPermission(Permission.APPS_READ)
    List<ClientView> list() {
        return service.list();
    }

    @GetMapping("/admin/api/clients/{id}")
    @RequiresPermission(Permission.APPS_READ)
    ResponseEntity<?> get(@PathVariable String id) {
        return service.get(id).<ResponseEntity<?>>map(ResponseEntity::ok).orElseGet(AdminClientController::notFound);
    }

    @PostMapping("/admin/api/clients")
    @RequiresPermission(Permission.APPS_MANAGE)
    ResponseEntity<?> create(@RequestBody ClientRequest body, HttpServletRequest request) {
        Map<String, String> errors = ClientRules.check(body.name(), body.type(), body.uris(), body.scopes(),
                body.grants(), body.pkceRequired());
        if (body.id() == null || !ClientRules.CLIENT_ID.matcher(body.id()).matches()) {
            errors.put("id", "3 to 100 characters: lower-case letters, digits and '-', not starting with '-'");
        } else if (ClientRules.RESERVED_IDS.contains(body.id())) {
            errors.put("id", "This id is reserved; choose another");
        } else if (body.id().startsWith(ClientRules.AGENT_ID_PREFIX)) {
            errors.put("id", "Ids starting with \"" + ClientRules.AGENT_ID_PREFIX + "\" are for AI agents");
        } else if (body.id().startsWith(ClientRules.DYNAMIC_ID_PREFIX)) {
            errors.put("id", "Ids starting with \"" + ClientRules.DYNAMIC_ID_PREFIX
                    + "\" are for self-registered apps");
        }
        if (!errors.isEmpty()) {
            return ApiProblems.validation(errors);
        }
        if (service.exists(body.id())) {
            return exists();
        }
        try {
            Created created = service.create(AdminGuard.currentAdmin(request), body.id(), body.name(), body.type(),
                    body.uris(), body.scopes(), body.grants(), body.pkceRequired());
            return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                    .body(CreatedView.of(created));
        } catch (DataIntegrityViolationException e) {
            return exists();
        }
    }

    @PutMapping("/admin/api/clients/{id}")
    @RequiresPermission(Permission.APPS_MANAGE)
    ResponseEntity<?> update(@PathVariable String id, @RequestBody ClientRequest body, HttpServletRequest request) {
        ClientView current = service.get(id).orElse(null);
        if (current == null) {
            return notFound();
        }
        if (current.agent()) {
            return agentClient();
        }
        if (body.type() != null && !body.type().equals(current.type())) {
            return ApiProblems.validation(Map.of("type", "The type of an app cannot change; create a new app"));
        }
        Map<String, String> errors = new LinkedHashMap<>(ClientRules.check(body.name(), current.type(), body.uris(),
                body.scopes(), body.grants(), body.pkceRequired()));
        if (current.dynamic() && !body.pkceRequired()) {
            errors.putIfAbsent("requirePkce", "A self-registered app always needs PKCE");
        }
        if (!errors.isEmpty()) {
            return ApiProblems.validation(errors);
        }
        return service.update(AdminGuard.currentAdmin(request), id, body.name(), body.uris(), body.scopes(),
                body.grants(), body.pkceRequired())
                .<ResponseEntity<?>>map(ResponseEntity::ok).orElseGet(AdminClientController::notFound);
    }

    @PostMapping("/admin/api/clients/{id}/secret")
    @RequiresPermission(Permission.APPS_MANAGE)
    ResponseEntity<?> rotateSecret(@PathVariable String id, HttpServletRequest request) {
        ClientView current = service.get(id).orElse(null);
        if (current == null) {
            return notFound();
        }
        if (current.agent()) {
            return agentClient();
        }
        if (!Client.TYPE_CONFIDENTIAL.equals(current.type())) {
            return ApiProblems.problem(HttpStatus.CONFLICT, "public_client", "A public app has no secret");
        }
        return service.rotateSecret(AdminGuard.currentAdmin(request), id)
                .<ResponseEntity<?>>map(created -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .body(CreatedView.of(created)))
                .orElseGet(AdminClientController::notFound);
    }

    @DeleteMapping("/admin/api/clients/{id}")
    @RequiresPermission(Permission.APPS_MANAGE)
    ResponseEntity<?> delete(@PathVariable String id, HttpServletRequest request) {
        if (service.isAgentClient(id)) {
            return agentClient();
        }
        return service.delete(AdminGuard.currentAdmin(request), id)
                ? ResponseEntity.noContent().build()
                : notFound();
    }

    private static ResponseEntity<?> notFound() {
        return ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such app");
    }

    private static ResponseEntity<?> agentClient() {
        return ApiProblems.problem(HttpStatus.CONFLICT, "agent_client",
                "This is an AI agent's client. Manage it on the Agents page.");
    }

    private static ResponseEntity<?> exists() {
        return ApiProblems.problem(HttpStatus.CONFLICT, "client_exists", "An app with this id already exists");
    }

    /**
     * An app registration from the console. Lists may be left out (empty); {@code requirePkce} left out means on.
     */
    record ClientRequest(String id, String name, String type, List<String> redirectUris, List<String> allowedScopes,
            List<String> grantTypes, Boolean requirePkce) {

        boolean pkceRequired() {
            return requirePkce == null || requirePkce;
        }

        List<String> uris() {
            return redirectUris == null ? List.of() : List.copyOf(redirectUris);
        }

        List<String> scopes() {
            return allowedScopes == null ? List.of() : List.copyOf(allowedScopes);
        }

        List<String> grants() {
            return grantTypes == null ? List.of() : List.copyOf(grantTypes);
        }
    }

    /** What the app form can offer. */
    record Options(List<ScopeOption> scopes, List<String> grantTypes) {
    }

    /**
     * One scope for the form.
     *
     * @param userOnly a scope that means "a person logged in"; a program (client_credentials) never gets it
     */
    record ScopeOption(String name, String description, boolean userOnly) {
    }

    /** The answer to create / rotate: the secret appears only for a confidential app. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CreatedView(ClientView client, String clientSecret) {

        static CreatedView of(Created created) {
            return new CreatedView(created.client(), created.clientSecret());
        }

        @Override
        public String toString() {
            return "CreatedView[" + client.id() + "]";
        }
    }
}
