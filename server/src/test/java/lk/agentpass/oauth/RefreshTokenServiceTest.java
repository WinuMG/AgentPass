package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.config.MasterKey;
import lk.agentpass.config.WebAuthnSettings;
import lk.agentpass.oauth.RefreshResult.Reason;
import lk.agentpass.oauth.RefreshResult.Rejected;
import lk.agentpass.oauth.RefreshResult.Rotated;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The rules of refresh token rotation, with a fixed clock and no database.
 */
class RefreshTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-18T10:00:00Z");
    private static final Instant LOGIN = NOW.minus(Duration.ofHours(2));
    private static final UUID USER = UUID.randomUUID();
    private static final List<String> SCOPES = List.of("openid", "email", "doctors:read");

    private final RefreshTokenRepository rows = mock(RefreshTokenRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Client app = client("test-app");
    private final Client otherApp = client("other-app");
    private RefreshTokenService service;

    @BeforeEach
    void setUp() {
        when(rows.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(users.existsByIdAndDisabledFalse(USER)).thenReturn(true);
        service = new RefreshTokenService(rows, new RefreshFamilies(rows, mock(RevokedAccessTokens.class)), users,
                Clock.fixed(NOW, ZoneOffset.UTC), properties(),
                mock(AuditService.class));
    }

    @Test
    void issueStoresOnlyTheHashWithTheFullLifetime() {
        var issued = service.issue(USER, "test-app", SCOPES, LOGIN);

        assertThat(issued.token()).matches("[A-Za-z0-9_-]{43}");
        assertThat(issued.row().getTokenHash()).isEqualTo(ClientSecrets.hash(issued.token())).hasSize(64);
        assertThat(issued.row().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofDays(30)));
        assertThat(issued.row().getAuthTime()).isEqualTo(LOGIN);
        assertThat(issued.row().getParentId()).isNull();
        assertThat(issued.row().getScopes()).isEqualTo(SCOPES);
        assertThat(issued.toString()).doesNotContain(issued.token());
    }

    @Test
    void rotationUsesUpTheOldRowAndTheNewOneInheritsFamilyAndExpiry() {
        RefreshToken old = stored("tok", NOW.plus(Duration.ofDays(3)));

        RefreshResult result = service.rotate("tok", app, Set.of());

        assertThat(result).isInstanceOfSatisfying(Rotated.class, rotated -> {
            assertThat(rotated.newToken()).isNotEqualTo("tok");
            assertThat(rotated.row().getFamilyId()).isEqualTo(old.getFamilyId());
            assertThat(rotated.row().getExpiresAt()).as("absolute lifetime").isEqualTo(old.getExpiresAt());
            assertThat(rotated.row().getAuthTime()).isEqualTo(LOGIN);
            assertThat(rotated.row().getScopes()).isEqualTo(SCOPES);
            assertThat(rotated.row().getTokenHash()).isEqualTo(ClientSecrets.hash(rotated.newToken()));
            assertThat(rotated.accessTokenScopes()).isEqualTo(SCOPES);
        });
        assertThat(old.getUsedAt()).isEqualTo(NOW);
        verify(rows, never()).revokeFamily(any(), any());
    }

    @Test
    void requestedScopesNarrowTheAccessTokenButNotTheRefreshToken() {
        stored("tok", NOW.plus(Duration.ofDays(3)));

        RefreshResult result = service.rotate("tok", app, Set.of("doctors:read", "openid"));

        assertThat(result).isInstanceOfSatisfying(Rotated.class, rotated -> {
            assertThat(rotated.accessTokenScopes()).containsExactly("openid", "doctors:read");
            assertThat(rotated.row().getScopes()).isEqualTo(SCOPES);
        });
    }

    @Test
    void scopesOutsideTheOriginalAreRefused() {
        stored("tok", NOW.plus(Duration.ofDays(3)));

        assertThat(service.rotate("tok", app, Set.of("openid", "payments:write")))
                .isEqualTo(new Rejected(Reason.SCOPE_EXCEEDED));
    }

    // The app's current settings (Day 21)

    @Test
    void aScopeTheAdminRemovedIsGoneFromTheAccessAndTheNextRefreshToken() {
        stored("tok", NOW.plus(Duration.ofDays(3)));
        app.update(app.getName(), app.getRedirectUris(), List.of("openid", "doctors:read"), app.getGrantTypes(), true);

        RefreshResult result = service.rotate("tok", app, Set.of());

        assertThat(result).isInstanceOfSatisfying(Rotated.class, rotated -> {
            assertThat(rotated.accessTokenScopes()).containsExactly("openid", "doctors:read");
            assertThat(rotated.row().getScopes()).as("for good: re-adding it later does not revive it")
                    .containsExactly("openid", "doctors:read");
        });
    }

    @Test
    void askingForAScopeTheAdminRemovedIsRefused() {
        stored("tok", NOW.plus(Duration.ofDays(3)));
        app.update(app.getName(), app.getRedirectUris(), List.of("openid"), app.getGrantTypes(), true);

        assertThat(service.rotate("tok", app, Set.of("email"))).isEqualTo(new Rejected(Reason.SCOPE_EXCEEDED));
    }

    @Test
    void whenTheAdminRemovedEveryScopeTheFamilyEnds() {
        RefreshToken old = stored("tok", NOW.plus(Duration.ofDays(3)));
        app.update(app.getName(), app.getRedirectUris(), List.of("profile"), app.getGrantTypes(), true);

        assertThat(service.rotate("tok", app, Set.of())).isEqualTo(new Rejected(Reason.NO_SCOPES_LEFT));
        verify(rows).revokeFamily(old.getFamilyId(), NOW);
        assertThat(old.getUsedAt()).isNull();
    }

    @Test
    void unknownTokenIsRefused() {
        when(rows.findByTokenHash(anyString())).thenReturn(Optional.empty());

        assertThat(service.rotate("nope", app, Set.of())).isEqualTo(new Rejected(Reason.UNKNOWN));
    }

    @Test
    void anotherClientsTokenIsRefusedBeforeAnyOtherCheck() {
        RefreshToken old = stored("tok", NOW.minus(Duration.ofDays(1)));
        old.markUsed(NOW.minus(Duration.ofDays(2)));

        assertThat(service.rotate("tok", otherApp, Set.of())).isEqualTo(new Rejected(Reason.WRONG_CLIENT));
        verify(rows, never()).revokeFamily(any(), any());
    }

    @Test
    void expiredTokenIsRefused() {
        stored("tok", NOW);

        assertThat(service.rotate("tok", app, Set.of())).isEqualTo(new Rejected(Reason.EXPIRED));
    }

    @Test
    void usedTokenRevokesTheFamilyAndIsRefused() {
        RefreshToken old = stored("tok", NOW.plus(Duration.ofDays(3)));
        old.markUsed(NOW.minus(Duration.ofMinutes(1)));

        assertThat(service.rotate("tok", app, Set.of())).isEqualTo(new Rejected(Reason.REUSED));

        verify(rows).revokeFamily(old.getFamilyId(), NOW);
        verify(rows, never()).save(any());
    }

    @Test
    void revokedTokenIsRefusedWithoutRevokingAgain() throws Exception {
        RefreshToken old = stored("tok", NOW.plus(Duration.ofDays(3)));
        setRevokedAt(old, NOW.minus(Duration.ofMinutes(5)));

        assertThat(service.rotate("tok", app, Set.of())).isEqualTo(new Rejected(Reason.REVOKED));
        verify(rows, never()).revokeFamily(any(), any());
    }

    @Test
    void tokenOfADeletedUserIsRefused() {
        stored("tok", NOW.plus(Duration.ofDays(3)));
        when(users.existsByIdAndDisabledFalse(USER)).thenReturn(false);

        assertThat(service.rotate("tok", app, Set.of())).isEqualTo(new Rejected(Reason.USER_GONE));
    }

    private RefreshToken stored(String plain, Instant expiresAt) {
        RefreshToken row = RefreshToken.firstOfFamily(ClientSecrets.hash(plain), USER, "test-app", SCOPES, LOGIN,
                NOW.minus(Duration.ofDays(1)), expiresAt);
        when(rows.findByTokenHash(ClientSecrets.hash(plain))).thenReturn(Optional.of(row));
        return row;
    }

    /** {@code revoked_at} is only ever written by {@code revokeFamily}; the entity has no setter on purpose. */
    private static void setRevokedAt(RefreshToken row, Instant when) throws Exception {
        var field = RefreshToken.class.getDeclaredField("revokedAt");
        field.setAccessible(true);
        field.set(row, when);
    }

    private static Client client(String id) {
        return Client.confidential(id, id, ClientSecrets.hash("s"), List.of("http://localhost:3000/callback"),
                SCOPES, List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN));
    }

    private static AgentPassProperties properties() {
        return new AgentPassProperties("https://id.example.com", Duration.ofMinutes(15), Duration.ofMinutes(15),
                Duration.ofDays(30), Duration.ofSeconds(60), Duration.ofMinutes(2),
                new AgentPassProperties.LoginRateLimit(5, 20, Duration.ofMinutes(15)),
                new MasterKey(Base64.getEncoder().encodeToString(new byte[32])), List.of(),
                new WebAuthnSettings("localhost", "AgentPass", List.of("http://localhost:8080"), Duration.ofMinutes(10),
                        10, Duration.ofMinutes(5)));
    }
}
