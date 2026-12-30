package lk.agentpass.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lk.agentpass.consents.ConsentQueries.AdminConsent;
import lk.agentpass.consents.ConsentQueries;
import lk.agentpass.consents.ConsentRevocationService;
import lk.agentpass.roles.Permission;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent consents in the admin console (FR-11). {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/consents?status=active|all&search=&page=&size=}: newest first.</li>
 *   <li>{@code POST /admin/api/consents/{id}/revoke}: 204 (also when already revoked); 404 unknown.</li>
 * </ul>
 */
@RestController
public class AdminConsentController {

    private final ConsentQueries queries;
    private final ConsentRevocationService revocation;

    public AdminConsentController(ConsentQueries queries, ConsentRevocationService revocation) {
        this.queries = queries;
        this.revocation = revocation;
    }

    @GetMapping("/admin/api/consents")
    @RequiresPermission(Permission.CONSENTS_READ)
    PageView<AdminConsent> list(@RequestParam(defaultValue = "active") String status,
            @RequestParam(defaultValue = "") String search, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        ConsentQueries.Page found = queries.adminPage(!"all".equals(status), search, page, size);
        return new PageView<>(found.items(), found.page(), found.size(), found.total());
    }

    @PostMapping("/admin/api/consents/{id}/revoke")
    @RequiresPermission(Permission.CONSENTS_MANAGE)
    ResponseEntity<?> revoke(@PathVariable UUID id, HttpServletRequest request) {
        if (!revocation.revokeByAdmin(AdminGuard.currentAdmin(request).getId(), id, request.getRemoteAddr())) {
            return ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such consent");
        }
        return ResponseEntity.noContent().build();
    }
}
