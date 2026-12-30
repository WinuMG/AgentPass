package lk.agentpass.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import lk.agentpass.keys.KeyRotationException;
import lk.agentpass.keys.KeyRotationService;
import lk.agentpass.keys.KeyService.KeyInfo;
import lk.agentpass.keys.KeyService.Promoted;
import lk.agentpass.roles.Permission;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Token-signing keys in the admin API (FR-17). {@link AdminGuard} has already checked the caller. No answer ever
 * carries key material: only kids, statuses and times.
 *
 * <ul>
 *   <li>{@code GET /admin/api/keys}: every key, newest first.</li>
 *   <li>{@code POST /admin/api/keys/rotate}: 201, a new next key; it is published but does not sign yet. 409
 *       {@code next_key_exists} if one is waiting.</li>
 *   <li>{@code POST /admin/api/keys/promote?force=false}: the next key starts signing; the active one is retired
 *       (its tokens keep working). 409 {@code no_next_key}, or {@code next_key_too_new} if it was published less
 *       than {@code agentpass.keys.min-publish-time} ago and {@code force} is not set.</li>
 *   <li>{@code DELETE /admin/api/keys/{kid}}: deletes a retired key at once (a leaked key); its tokens stop
 *       working. 409 {@code not_retired} for the next or active key.</li>
 * </ul>
 * Retired keys are deleted by the daily job once their tokens have expired; see {@code keys.KeyRotationJob}.
 */
@RestController
public class AdminKeyController {

    private final KeyRotationService rotation;

    public AdminKeyController(KeyRotationService rotation) {
        this.rotation = rotation;
    }

    @GetMapping("/admin/api/keys")
    @RequiresPermission(Permission.KEYS_READ)
    List<KeyInfo> list() {
        return rotation.list();
    }

    @PostMapping("/admin/api/keys/rotate")
    @RequiresPermission(Permission.KEYS_MANAGE)
    ResponseEntity<KeyInfo> rotate(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(rotation.rotate(adminId(request)));
    }

    @PostMapping("/admin/api/keys/promote")
    @RequiresPermission(Permission.KEYS_MANAGE)
    Promoted promote(@RequestParam(defaultValue = "false") boolean force, HttpServletRequest request) {
        return rotation.promote(adminId(request), force);
    }

    @DeleteMapping("/admin/api/keys/{kid}")
    @RequiresPermission(Permission.KEYS_MANAGE)
    ResponseEntity<?> delete(@PathVariable String kid, HttpServletRequest request) {
        if (!rotation.deleteRetired(adminId(request), kid)) {
            return ApiProblems.problem(HttpStatus.NOT_FOUND, "not_found", "No such key");
        }
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(KeyRotationException.class)
    ResponseEntity<ProblemDetail> refused(KeyRotationException e) {
        return ApiProblems.problem(HttpStatus.CONFLICT, e.reason().code(), e.reason().message());
    }

    private static UUID adminId(HttpServletRequest request) {
        return AdminGuard.currentAdmin(request).getId();
    }
}
