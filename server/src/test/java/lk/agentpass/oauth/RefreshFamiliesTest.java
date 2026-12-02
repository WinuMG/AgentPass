package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ending a refresh token family also stops the access tokens issued with it, but only once the revocation is
 * committed: a rolled-back revocation must leave every token working.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RefreshFamiliesTest {

    @Autowired
    private RefreshFamilies families;

    @Autowired
    private RefreshTokenRepository rows;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private SignupService signupService;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PlatformTransactionManager transactions;

    private User user;
    private String clientId;
    private Instant now;

    @BeforeEach
    void setUp() {
        user = signupService.signup("user-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        clientId = "app-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "App", ClientSecrets.hash("secret"),
                List.of("http://localhost:3000/callback"), List.of("openid"),
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN)));
        now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    }

    @Test
    void aCommittedRevocationDenyListsTheAccessTokensStillAlive() {
        RefreshToken alive = row(UUID.randomUUID().toString(), now.plus(Duration.ofMinutes(15)));

        new TransactionTemplate(transactions).executeWithoutResult(
                status -> families.revokeFamily(alive.getFamilyId(), now));

        assertThat(redis.hasKey(RevokedAccessTokens.KEY_PREFIX + alive.getAccessTokenJti())).isTrue();
        assertThat(rows.findById(alive.getId()).orElseThrow().getRevokedAt()).isNotNull();
    }

    @Test
    void aRolledBackRevocationDenyListsNothing() {
        RefreshToken alive = row(UUID.randomUUID().toString(), now.plus(Duration.ofMinutes(15)));

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            families.revokeFamily(alive.getFamilyId(), now);
            status.setRollbackOnly();
        });

        assertThat(redis.hasKey(RevokedAccessTokens.KEY_PREFIX + alive.getAccessTokenJti())).isFalse();
        assertThat(rows.findById(alive.getId()).orElseThrow().getRevokedAt()).isNull();
    }

    @Test
    void anAccessTokenThatHasExpiredNeedsNoEntry() {
        RefreshToken expired = row(UUID.randomUUID().toString(), now.minus(Duration.ofMinutes(1)));

        families.revokeFamily(expired.getFamilyId(), now);

        assertThat(redis.hasKey(RevokedAccessTokens.KEY_PREFIX + expired.getAccessTokenJti())).isFalse();
    }

    @Test
    void disablingAUserStopsTheAccessTokensOfEveryLogin() {
        RefreshToken first = row(UUID.randomUUID().toString(), now.plus(Duration.ofMinutes(10)));
        RefreshToken second = row(UUID.randomUUID().toString(), now.plus(Duration.ofMinutes(10)));

        assertThat(families.revokeAllForUser(user.getId(), now)).isEqualTo(2);

        assertThat(redis.hasKey(RevokedAccessTokens.KEY_PREFIX + first.getAccessTokenJti())).isTrue();
        assertThat(redis.hasKey(RevokedAccessTokens.KEY_PREFIX + second.getAccessTokenJti())).isTrue();
    }

    @Test
    void aRowFromBeforeTheAccessTokenWasRecordedIsStillRevoked() {
        RefreshToken old = rows.save(RefreshToken.firstOfFamily(ClientSecrets.hash(UUID.randomUUID().toString()),
                user.getId(), clientId, List.of("openid"), now, now, now.plus(Duration.ofDays(30))));

        assertThat(families.revokeFamily(old.getFamilyId(), now)).isEqualTo(1);
    }

    /** A refresh token row (its own family) whose access token expires at {@code accessExpiresAt}. */
    private RefreshToken row(String accessJti, Instant accessExpiresAt) {
        return rows.save(RefreshToken.firstOfFamily(ClientSecrets.hash(UUID.randomUUID().toString()), user.getId(),
                        clientId, List.of("openid"), now, now, now.plus(Duration.ofDays(30)))
                .withAccessToken(accessJti, accessExpiresAt));
    }
}
