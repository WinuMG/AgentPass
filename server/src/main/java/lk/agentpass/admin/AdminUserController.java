package lk.agentpass.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.admin.AdminUserService.MeView;
import lk.agentpass.admin.AdminUserService.Outcome;
import lk.agentpass.admin.AdminUserService.UserView;
import lk.agentpass.roles.Permission;
import lk.agentpass.roles.Role;
import lk.agentpass.web.ApiProblems;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Accounts in the admin console (FR-09). {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/me}: the person using the console, with their roles and permissions.</li>
 *   <li>{@code GET /admin/api/roles}: every role and what it may do.</li>
 *   <li>{@code PUT /admin/api/users/{id}/roles} {@code {"roles": ["DEVELOPER"]}}: exactly these roles from now on.</li>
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

    /** The person using the console (so it can leave out what they may not do, and actions on their own row). */
    @GetMapping("/admin/api/me")
    @RequiresPermission(Permission.CONSOLE_USE)
    MeView me(HttpServletRequest request) {
        return service.me(AdminGuard.currentUser(request));
    }

    @GetMapping("/admin/api/roles")
    @RequiresPermission(Permission.USERS_READ)
    List<RoleView> roles() {
        return Arrays.stream(Role.values()).map(role -> new RoleView(role.name(),
                role.permissions().stream().map(Permission::value).toList())).toList();
    }

    @PutMapping("/admin/api/users/{id}/roles")
    @RequiresPermission(Permission.ROLES_MANAGE)
    ResponseEntity<?> changeRoles(@PathVariable UUID id, @RequestBody RolesRequest body, HttpServletRequest request) {
        if (body.roles() == null) {
            return ApiProblems.validation(Map.of("roles", "Send the list of roles; an empty list removes them all"));
        }
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (String name : body.roles()) {
            Optional<Role> role = Role.of(name);
            if (role.isEmpty()) {
                return ApiProblems.validation(Map.of("roles", "Known roles: " + String.join(", ",
                        Arrays.stream(Role.values()).map(Role::name).toList())));
            }
            roles.add(role.get());
        }
        return answer(service.changeRoles(AdminGuard.currentAdmin(request), id, roles));
    }

    @GetMapping("/admin/api/users")
    @RequiresPermission(Permission.USERS_READ)
    PageView<UserView> list(@RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.search(search, page, size);
    }

    @PostMapping("/admin/api/users/{id}/disable")
    @RequiresPermission(Permission.USERS_MANAGE)
    ResponseEntity<?> disable(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.disable(AdminGuard.currentAdmin(request), id));
    }

    @PostMapping("/admin/api/users/{id}/enable")
    @RequiresPermission(Permission.USERS_MANAGE)
    ResponseEntity<?> enable(@PathVariable UUID id, HttpServletRequest request) {
        return answer(service.enable(AdminGuard.currentAdmin(request), id));
    }

    @DeleteMapping("/admin/api/users/{id}")
    @RequiresPermission(Permission.USERS_MANAGE)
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
    @RequiresPermission(Permission.USERS_MANAGE)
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

    record RolesRequest(List<String> roles) {
    }

    /** One role and the names of its permissions, for the table on the Users page. */
    record RoleView(String role, List<String> permissions) {
    }
}
