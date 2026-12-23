package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.oauth.RefreshResult.Reason;
import lk.agentpass.oauth.RefreshResult.Rejected;
import lk.agentpass.oauth.RefreshResult.Rotated;
import lk.agentpass.oauth.RefreshTokenService.IssuedRefreshToken;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The nightly clean-up deletes whole refresh token families whose lifetime ended more than a day ago, and nothing
 * else: a family that is still alive (or only just expired) keeps every row, so rotation and reuse detection work
 * exactly as before.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RefreshTokenPurgeJobTest {

    @Autowired
    private RefreshTokenPurgeJob job;

    @Autowired
    private RefreshTokenService service;

    @Autowired
    private RefreshTokenRepository rows;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private SignupService signupService;

    @Autowired
    private JdbcTemplate jdbc;

    private User user;
    private Client client;

    @BeforeEach
    void setUp() {
        user = signupService.signup("purge-" + UUID.randomUUID() + "@example.com", "correct horse battery");
        client = clients.save(Client.confidential("purge-app-" + UUID.randomUUID(), "App", ClientSecrets.hash("s"),
                List.of("http://localhost:3000/callback"), List.of("openid"),
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN)));
    }

    @Test
    void deletesFamiliesThatEndedMoreThanADayAgoWithAllTheirRows() {
        UUID oldFamily = familyOfTwo();
        endFamily(oldFamily, Instant.now().minus(RefreshTokenPurgeJob.KEEP_AFTER_EXPIRY).minus(Duration.ofHours(1)));

        int deleted = job.purgeExpired();

        assertThat(deleted).isGreaterThanOrEqualTo(2);
        assertThat(rows.findByFamilyIdOrderByCreatedAt(oldFamily)).isEmpty();
    }

    @Test
    void keepsLiveFamiliesAndFamiliesThatEndedLessThanADayAgo() {
        UUID live = familyOfTwo();
        UUID justEnded = familyOfTwo();
        endFamily(justEnded, Instant.now().minus(Duration.ofHours(1)));

        job.purgeExpired();

        assertThat(rows.findByFamilyIdOrderByCreatedAt(live)).hasSize(2);
        assertThat(rows.findByFamilyIdOrderByCreatedAt(justEnded)).hasSize(2);
    }

    @Test
    void aPurgedTokenIsRefusedLikeAnyUnknownOne() {
        IssuedRefreshToken issued = service.issue(user.getId(), client.getId(), List.of("openid"), Instant.now());
        endFamily(issued.row().getFamilyId(), Instant.now().minus(Duration.ofDays(2)));

        job.purgeExpired();

        assertThat(service.rotate(issued.token(), client, Set.of())).isEqualTo(new Rejected(Reason.UNKNOWN));
    }

    @Test
    void reuseDetectionStillWorksInAFamilyTheJobLeftAlone() {
        IssuedRefreshToken first = service.issue(user.getId(), client.getId(), List.of("openid"), Instant.now());
        assertThat(service.rotate(first.token(), client, Set.of())).isInstanceOf(Rotated.class);

        job.purgeExpired();

        assertThat(service.rotate(first.token(), client, Set.of())).isEqualTo(new Rejected(Reason.REUSED));
    }

    /** A family of two rows (the second one's parent is the first), as after one refresh. */
    private UUID familyOfTwo() {
        IssuedRefreshToken first = service.issue(user.getId(), client.getId(), List.of("openid"), Instant.now());
        RefreshResult rotated = service.rotate(first.token(), client, Set.of());
        assertThat(rotated).isInstanceOf(Rotated.class);
        return first.row().getFamilyId();
    }

    private void endFamily(UUID familyId, Instant endedAt) {
        jdbc.update("UPDATE refresh_tokens SET expires_at = ? WHERE family_id = ?", Timestamp.from(endedAt),
                familyId);
    }
}
