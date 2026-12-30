package lk.agentpass.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.admin.AdminUserService.Outcome;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.authn.passkey.PasskeyRepository;
import lk.agentpass.authn.totp.TotpService;
import lk.agentpass.oauth.RefreshFamilies;
import lk.agentpass.oauth.RefreshTokenRepository;
import lk.agentpass.oauth.RevokedAccessTokens;
import lk.agentpass.roles.Role;
import lk.agentpass.roles.UserRoles;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The safety rules of the admin user actions, without a database.
 */
class AdminUserServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
    private final UserRoles roles = mock(UserRoles.class);
    private final AdminUserService service = new AdminUserService(users, roles,
            new RefreshFamilies(refreshTokens, mock(RevokedAccessTokens.class)),
            mock(PasskeyRepository.class), mock(TotpService.class), Clock.systemUTC(), mock(AuditService.class));

    @Test
    void theLastActiveAdminCanNeverBeDisabledOrDeleted() {
        User actor = user(UUID.randomUUID());
        User lastAdmin = user(UUID.randomUUID());
        when(users.findById(lastAdmin.getId())).thenReturn(Optional.of(lastAdmin));
        when(roles.of(lastAdmin.getId())).thenReturn(Set.of(Role.ADMIN));
        when(roles.lockAndCountActiveAdmins()).thenReturn(1);

        assertThat(service.disable(actor, lastAdmin.getId())).isEqualTo(Outcome.LAST_ADMIN);
        assertThat(service.delete(actor, lastAdmin.getId())).isEqualTo(Outcome.LAST_ADMIN);
        assertThat(service.changeRoles(actor, lastAdmin.getId(), Set.of(Role.AUDITOR))).isEqualTo(Outcome.LAST_ADMIN);
        verify(roles, never()).replace(any(), any(), any());
        verify(refreshTokens, never()).revokeAllForUser(any(), any());
        verify(users, never()).delete(any());
    }

    @Test
    void disablingRevokesTheRefreshTokens() {
        User actor = user(UUID.randomUUID());
        User target = user(UUID.randomUUID());
        when(users.findById(target.getId())).thenReturn(Optional.of(target));

        assertThat(service.disable(actor, target.getId())).isEqualTo(Outcome.DONE);

        assertThat(target.isDisabled()).isTrue();
        verify(refreshTokens).revokeAllForUser(any(), any());
    }

    @Test
    void searchPatternsEscapeLikeCharacters() {
        assertThat(AdminUserService.likePattern(" A_B%c\\d ")).isEqualTo("%a\\_b\\%c\\\\d%");
        assertThat(AdminUserService.likePattern(null)).isEqualTo("%%");
    }

    private static User user(UUID id) {
        User user = User.withPassword(id + "@example.com", "hash");
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }
}
