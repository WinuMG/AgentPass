package lk.agentpass.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.authn.passkey.PasskeyRepository;
import lk.agentpass.authn.totp.TotpService;
import lk.agentpass.oauth.RefreshFamilies;
import lk.agentpass.roles.Permission;
import lk.agentpass.roles.Role;
import lk.agentpass.roles.UserRoles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What an admin can do with accounts (FR-09). Two safety rules: an admin never acts on their own account here, and
 * the last active admin can never be disabled, deleted or lose that role, so the console cannot lock everyone out.
 */
@Service
public class AdminUserService {

    static final int MAX_PAGE_SIZE = 100;

    private static final Logger LOG = LoggerFactory.getLogger(AdminUserService.class);

    private final UserRepository users;
    private final UserRoles userRoles;
    private final AuditService audit;
    private final RefreshFamilies refreshTokens;
    private final PasskeyRepository passkeys;
    private final TotpService totp;
    private final Clock clock;

    public AdminUserService(UserRepository users, UserRoles userRoles, RefreshFamilies refreshTokens,
            PasskeyRepository passkeys, TotpService totp, Clock clock, AuditService audit) {
        this.users = users;
        this.userRoles = userRoles;
        this.refreshTokens = refreshTokens;
        this.passkeys = passkeys;
        this.totp = totp;
        this.clock = clock;
        this.audit = audit;
    }

    /** Outcome of an admin action on an account. */
    public enum Outcome {
        DONE,
        NOT_FOUND,
        SELF,
        LAST_ADMIN
    }

    /** Accounts whose email contains {@code search} (any letter case), newest first. */
    @Transactional(readOnly = true)
    public PageView<UserView> search(String search, int page, int size) {
        int safeSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        PageRequest request = PageRequest.of(Math.max(page, 0), safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<User> found = users.searchByEmail(likePattern(search), request);
        Map<UUID, Set<Role>> roles = userRoles.of(found.getContent().stream().map(User::getId).toList());
        return new PageView<>(found.getContent().stream()
                .map(user -> view(user, roles.getOrDefault(user.getId(), Set.of()))).toList(), found.getNumber(),
                found.getSize(), found.getTotalElements());
    }

    /** Disables the account and ends every refresh token it has; its sessions stop at their next request. */
    @Transactional
    public Outcome disable(User admin, UUID userId) {
        Optional<User> user = users.findById(userId);
        Outcome refused = refusal(admin, user);
        if (refused != null) {
            return refused;
        }
        user.get().setDisabled(true);
        int revoked = refreshTokens.revokeAllForUser(userId, clock.instant());
        LOG.info("Admin {} disabled user {} ({} refresh tokens revoked)", admin.getId(), userId, revoked);
        audit.record(AuditEvent.of(AuditEventType.ADMIN_USER_DISABLED).withUser(userId)
                .withDetails(Map.of("admin_id", admin.getId().toString())));
        return Outcome.DONE;
    }

    @Transactional
    public Outcome enable(User admin, UUID userId) {
        Optional<User> user = users.findById(userId);
        if (user.isEmpty()) {
            return Outcome.NOT_FOUND;
        }
        if (user.get().getId().equals(admin.getId())) {
            return Outcome.SELF;
        }
        user.get().setDisabled(false);
        LOG.info("Admin {} enabled user {}", admin.getId(), userId);
        audit.record(AuditEvent.of(AuditEventType.ADMIN_USER_ENABLED).withUser(userId)
                .withDetails(Map.of("admin_id", admin.getId().toString())));
        return Outcome.DONE;
    }

    @Transactional
    public Outcome delete(User admin, UUID userId) {
        Optional<User> user = users.findById(userId);
        Outcome refused = refusal(admin, user);
        if (refused != null) {
            return refused;
        }
        users.delete(user.get());
        users.flush();
        LOG.info("Admin {} deleted user {}", admin.getId(), userId);
        audit.record(AuditEvent.of(AuditEventType.ADMIN_USER_DELETED).withUser(userId)
                .withDetails(Map.of("admin_id", admin.getId().toString())));
        return Outcome.DONE;
    }

    /** Turns two-step login off for a user who lost their phone (after checking who they are outside AgentPass). */
    @Transactional
    public Outcome resetTotp(User admin, UUID userId) {
        if (!users.existsById(userId)) {
            return Outcome.NOT_FOUND;
        }
        if (userId.equals(admin.getId())) {
            return Outcome.SELF;
        }
        totp.disable(userId);
        LOG.info("Admin {} reset 2-step verification of user {}", admin.getId(), userId);
        audit.record(AuditEvent.of(AuditEventType.ADMIN_TOTP_RESET).withUser(userId)
                .withDetails(Map.of("admin_id", admin.getId().toString())));
        return Outcome.DONE;
    }

    /** Why an action that removes access must not happen, or {@code null} when it may. */
    private Outcome refusal(User admin, Optional<User> user) {
        if (user.isEmpty()) {
            return Outcome.NOT_FOUND;
        }
        if (user.get().getId().equals(admin.getId())) {
            return Outcome.SELF;
        }
        return isLastAdmin(user.get()) ? Outcome.LAST_ADMIN : null;
    }

    private boolean isLastAdmin(User user) {
        return !user.isDisabled() && userRoles.of(user.getId()).contains(Role.ADMIN)
                && userRoles.lockAndCountActiveAdmins() <= 1;
    }

    /**
     * Gives an account exactly these console roles (none makes it a normal user again). It works from the account's
     * next request on, in the sessions it already has.
     */
    @Transactional
    public Outcome changeRoles(User admin, UUID userId, Set<Role> wanted) {
        Optional<User> user = users.findById(userId);
        if (user.isEmpty()) {
            return Outcome.NOT_FOUND;
        }
        if (userId.equals(admin.getId())) {
            return Outcome.SELF;
        }
        if (!wanted.contains(Role.ADMIN) && isLastAdmin(user.get())) {
            return Outcome.LAST_ADMIN;
        }
        Set<Role> before = userRoles.of(userId);
        if (before.equals(wanted)) {
            return Outcome.DONE;
        }
        userRoles.replace(userId, wanted, admin.getId());
        LOG.info("Admin {} changed the roles of user {} from {} to {}", admin.getId(), userId, before, wanted);
        audit.record(AuditEvent.of(AuditEventType.ADMIN_ROLES_CHANGED).withUser(userId)
                .withDetails(Map.of("admin_id", admin.getId().toString(), "before", names(before),
                        "after", names(wanted))));
        return Outcome.DONE;
    }

    /** The account using the console, and what it may do there. */
    MeView me(ConsoleUser caller) {
        return new MeView(caller.id(), caller.user().getEmail(), caller.roles().contains(Role.ADMIN),
                names(caller.roles()),
                Role.permissionsOf(caller.roles()).stream().map(Permission::value).toList());
    }

    private UserView view(User user, Set<Role> roles) {
        return new UserView(user.getId(), user.getEmail(), user.isEmailVerified(), user.getCreatedAt(),
                user.isDisabled(), roles.contains(Role.ADMIN), names(roles), totp.isEnabled(user.getId()),
                passkeys.countByUserId(user.getId()));
    }

    /** The role names in their fixed order, whatever set they come from. */
    private static List<String> names(Set<Role> roles) {
        return roles.stream().sorted().map(Role::name).toList();
    }

    /** {@code %text%}, lower-case, with LIKE's own characters escaped so "a_b" means exactly "a_b". */
    static String likePattern(String search) {
        String text = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    /**
     * What the console shows about an account. Never the password hash or any secret.
     */
    public record UserView(UUID id, String email, boolean emailVerified, Instant createdAt, boolean disabled,
            boolean admin, List<String> roles, boolean totpEnabled, long passkeyCount) {
    }

    /**
     * Who is using the console. The console shows only what {@code permissions} allows; {@link AdminGuard} decides.
     */
    public record MeView(UUID id, String email, boolean admin, List<String> roles, List<String> permissions) {
    }
}
