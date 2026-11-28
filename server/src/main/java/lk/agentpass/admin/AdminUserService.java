package lk.agentpass.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.authn.passkey.PasskeyRepository;
import lk.agentpass.authn.totp.TotpService;
import lk.agentpass.oauth.RefreshTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What an admin can do with accounts (FR-09). Two safety rules: an admin never acts on their own account here, and
 * the last active admin can never be disabled or deleted, so the console cannot lock everyone out.
 */
@Service
public class AdminUserService {

    static final int MAX_PAGE_SIZE = 100;

    private static final Logger LOG = LoggerFactory.getLogger(AdminUserService.class);

    private final UserRepository users;
    private final AuditService audit;
    private final RefreshTokenRepository refreshTokens;
    private final PasskeyRepository passkeys;
    private final TotpService totp;
    private final Clock clock;

    public AdminUserService(UserRepository users, RefreshTokenRepository refreshTokens, PasskeyRepository passkeys,
            TotpService totp, Clock clock, AuditService audit) {
        this.users = users;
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
        return new PageView<>(found.getContent().stream().map(this::view).toList(), found.getNumber(),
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
        if (user.get().isAdmin() && !user.get().isDisabled() && users.countByAdminTrueAndDisabledFalse() <= 1) {
            return Outcome.LAST_ADMIN;
        }
        return null;
    }

    UserView view(User user) {
        return new UserView(user.getId(), user.getEmail(), user.isEmailVerified(), user.getCreatedAt(),
                user.isDisabled(), user.isAdmin(), totp.isEnabled(user.getId()),
                passkeys.countByUserId(user.getId()));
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
            boolean admin, boolean totpEnabled, long passkeyCount) {
    }
}
