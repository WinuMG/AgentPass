package lk.agentpass.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lk.agentpass.admin.AdminUserService.Outcome;
import lk.agentpass.admin.AdminUserService.UserView;
import lk.agentpass.web.ApiProblems;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Accounts in the admin console (FR-09). {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/me}: the admin using the console.</li>
 *   <li>{@code GET /admin/api/users?search=&page=&size=}: a page of accounts (never password hashes).</li>
 *   <li>{@code POST /admin/api/users/{id}/disable}, {@code .../enable}, {@code DELETE /admin/api/users/{id}}.</li>
 *   <li>{@code DELETE /admin/api/users/{id}/totp}: turn off a user's two-step login (lost phone).</li>
 * </ul>
 * 404 unknown account, 409 {@code self} (not on your own account), 409 {@code last_admin}.
 */
@RestController
public class AdminUserController {

    private final AdminUserService service;

    public AdminUserController(AdminUserService service) {
        this.service = service;
    }

    /** The admin using the console (so it can leave out actions on their own row). */
    @GetMapping("/admin/api/me")
    UserView me(HttpServletRequest request) {
        return service.view(AdminGuard.currentAdmin(request));
    }

    @GetMapping("/admin/api/users")
    PageView<UserView> list(@RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.search(search, page, size);
    }

    @PostMapping("/admin/api/users/{id}/disable")
    ResponseEntity<?> disable(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.disable(AdminGuard.currentAdmin(request), id));
    }

    @PostMapping("/admin/api/users/{id}/enable")
    ResponseEntity<?> enable(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.enable(AdminGuard.currentAdmin(request), id));
    }

    @DeleteMapping("/admin/api/users/{id}")
    ResponseEntity<?> delete(@PathVariable UUID id, HttpServletRequest request) {
        try {
            return answer(service.delete(AdminGuard.currentAdmin(request), id));
        } catch (DataIntegrityViolationException e) {
            // For example: the account still owns AI agents (week 4); those must be removed first.
            return ApiProblems.problem(HttpStatus.CONFLICT, "user_in_use",
                    "This account still owns other records. Disable it instead.");
        }
    }

    @DeleteMapping("/admin/api/users/{id}/totp")
    ResponseEntity<?> resetTotp(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.resetTotp(AdminGuard.currentAdmin(request), id));
    }

    private static ResponseEntity<?> answer(Outcome outcome) {
        return switch (outcome) {
            case DONE -> ResponseEntity.noContent().build();
            case NOT_FOUND -> ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such account");
            case SELF -> ApiProblems.problem(HttpStatus.CONFLICT, "self",
                    "You cannot do this to your own account");
            case LAST_ADMIN -> ApiProblems.problem(HttpStatus.CONFLICT, "last_admin",
                    "This is the last active admin; make another admin first");
        };
    }
}
