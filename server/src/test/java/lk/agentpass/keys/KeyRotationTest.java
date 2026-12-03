package lk.agentpass.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.SignedJWT;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.MovableClockConfig;
import lk.agentpass.MutableClock;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.keys.KeyRotationException.Reason;
import lk.agentpass.keys.KeyService.KeyInfo;
import lk.agentpass.keys.KeyService.Promoted;
import lk.agentpass.oauth.AccessTokenVerification;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import lk.agentpass.oauth.AccessTokenVerifier;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientRepository;
import lk.agentpass.oauth.ClientSecrets;
import lk.agentpass.oauth.TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Changing the signing key safely (FR-17, Day 52), against a real PostgreSQL: tokens signed before a rotation keep
 * working until their key is deleted, and {@code /jwks.json} always shows every key a valid token may name.
 */
@Import({TestcontainersConfiguration.class, MovableClockConfig.class})
@SpringBootTest
@AutoConfigureMockMvc
class KeyRotationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private KeyService keyService;

    @Autowired
    private KeyRotationService rotation;

    @Autowired
    private PublicKeySource publicKeys;

    @Autowired
    private TokenService tokens;

    @Autowired
    private AccessTokenVerifier verifier;

    @Autowired
    private ClientRepository clients;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MutableClock clock;

    private String clientId;

    @BeforeEach
    void setUp() {
        // Every test starts with one active key that has just started signing.
        jdbc.update("delete from signing_keys where status <> 'active'");
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("update signing_keys set created_at = ?, activated_at = ? where status = 'active'", now, now);
        publicKeys.invalidate();
        keyService.refreshActive();
        // The app's created_at is real time; keep the clock ahead of it so tokens count as issued after it.
        clock.advance(Duration.ofHours(1));
        clientId = "rotation-" + UUID.randomUUID();
        clients.save(Client.confidential(clientId, "Rotation test", ClientSecrets.hash("s"),
                List.of("https://app.example.com/callback"), List.of("openid"), List.of("client_credentials")));
        clock.advance(Duration.ofSeconds(1));
    }

    @Test
    void aNextKeyIsPublishedButDoesNotSign() throws Exception {
        String activeKid = keyService.activeSigningKey().getKeyID();

        KeyInfo next = rotation.rotate(null);

        assertThat(next.status()).isEqualTo(SigningKey.STATUS_NEXT);
        assertThat(publishedKids()).containsExactlyInAnyOrder(activeKid, next.kid());
        assertThat(kidOf(issue())).isEqualTo(activeKid);
    }

    @Test
    void aTokenSignedBeforePromoteStillWorksAfterIt() throws Exception {
        String oldKid = keyService.activeSigningKey().getKeyID();
        KeyInfo next = rotation.rotate(null);
        clock.advance(Duration.ofMinutes(11));
        String oldToken = issue();

        Promoted promoted = rotation.promote(null, false);

        assertThat(promoted).isEqualTo(new Promoted(next.kid(), oldKid));
        assertThat(verifier.verify(oldToken)).isInstanceOf(Verified.class);
        String newToken = issue();
        assertThat(kidOf(newToken)).isEqualTo(next.kid());
        assertThat(verifier.verify(newToken)).isInstanceOf(Verified.class);
        assertThat(statusOf(oldKid)).isEqualTo(SigningKey.STATUS_RETIRED);
    }

    @Test
    void jwksShowsTheNextActiveAndRetiredKeys() throws Exception {
        String retired = keyService.activeSigningKey().getKeyID();
        String active = rotation.rotate(null).kid();
        clock.advance(Duration.ofSeconds(1));
        rotation.promote(null, true);
        String next = rotation.rotate(null).kid();

        assertThat(publishedKids()).containsExactlyInAnyOrder(next, active, retired);
        assertThat(rotation.list()).extracting(KeyInfo::kid, KeyInfo::status).containsExactly(
                tuple(next, SigningKey.STATUS_NEXT),
                tuple(active, SigningKey.STATUS_ACTIVE),
                tuple(retired, SigningKey.STATUS_RETIRED));
    }

    @Test
    void cleanupDeletesARetiredKeyOnlyAfterItsTokensHaveExpired() throws Exception {
        String oldKid = keyService.activeSigningKey().getKeyID();
        rotation.rotate(null);
        rotation.promote(null, true);

        // The longest token lives 15 minutes, plus a 1-hour margin.
        clock.advance(Duration.ofMinutes(75));
        assertThat(rotation.cleanup(null)).isEmpty();
        assertThat(publishedKids()).contains(oldKid);

        clock.advance(Duration.ofSeconds(1));
        assertThat(rotation.cleanup(null)).containsExactly(oldKid);
        assertThat(publishedKids()).doesNotContain(oldKid);
        assertThat(jdbc.queryForObject("select count(*) from audit_events where event_type = 'key.deleted'"
                + " and details->>'kid' = ? and details->>'reason' = 'expired' and details->>'by' = 'scheduler'",
                Integer.class, oldKid)).isEqualTo(1);
    }

    @Test
    void aTokenFailsOnceItsKeyIsDeleted() throws Exception {
        String oldKid = keyService.activeSigningKey().getKeyID();
        rotation.rotate(null);
        String oldToken = issue();
        rotation.promote(null, true);
        assertThat(verifier.verify(oldToken)).isInstanceOf(Verified.class);

        // A leaked key is deleted at once, while its tokens have not expired yet.
        assertThat(rotation.deleteRetired(null, oldKid)).isTrue();

        AccessTokenVerification result = verifier.verify(oldToken);
        assertThat(result).isInstanceOfSatisfying(Rejected.class,
                rejected -> assertThat(rejected.reason()).contains("no matching key"));
    }

    @Test
    void onlyARetiredKeyCanBeDeletedByHand() {
        String activeKid = keyService.activeSigningKey().getKeyID();
        String nextKid = rotation.rotate(null).kid();

        assertThatThrownBy(() -> rotation.deleteRetired(null, activeKid)).isInstanceOf(KeyRotationException.class)
                .extracting(e -> ((KeyRotationException) e).reason()).isEqualTo(Reason.NOT_RETIRED);
        assertThatThrownBy(() -> rotation.deleteRetired(null, nextKid)).isInstanceOf(KeyRotationException.class);
        assertThat(rotation.deleteRetired(null, "no-such-kid")).isFalse();
    }

    @Test
    void stepsOutOfOrderAreRefused() {
        assertThatThrownBy(() -> rotation.promote(null, true)).isInstanceOfSatisfying(KeyRotationException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NO_NEXT_KEY));

        rotation.rotate(null);
        assertThatThrownBy(() -> rotation.rotate(null)).isInstanceOfSatisfying(KeyRotationException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NEXT_KEY_EXISTS));
        // Published a moment ago: APIs may not have it yet.
        assertThatThrownBy(() -> rotation.promote(null, false)).isInstanceOfSatisfying(KeyRotationException.class,
                e -> assertThat(e.reason()).isEqualTo(Reason.NEXT_KEY_TOO_NEW));
    }

    @Test
    void twoPromotesAtOnceLeaveExactlyOneActiveKey() throws Exception {
        String nextKid = rotation.rotate(null).kid();

        List<Object> outcomes = race(() -> keyService.promote(Duration.ZERO));

        assertThat(outcomes).filteredOn(Promoted.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(KeyRotationException.class::isInstance)
                .allSatisfy(e -> assertThat(((KeyRotationException) e).reason()).isEqualTo(Reason.NO_NEXT_KEY))
                .hasSize(1);
        assertThat(jdbc.queryForList("select kid from signing_keys where status = 'active'", String.class))
                .containsExactly(nextKid);
    }

    @Test
    void twoRotatesAtOnceMakeOneNextKey() throws Exception {
        List<Object> outcomes = race(keyService::createNext);

        assertThat(outcomes).filteredOn(KeyInfo.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(KeyRotationException.class::isInstance).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from signing_keys where status = 'next'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void theDailyJobPublishesThenPromotesThenCleansUp() {
        String firstKid = keyService.activeSigningKey().getKeyID();

        // A young key: nothing to do.
        rotation.runSchedule();
        assertThat(statuses()).containsExactly(SigningKey.STATUS_ACTIVE);

        // 30 days later: a next key is published, but not promoted in the same run.
        clock.advance(Duration.ofDays(30));
        rotation.runSchedule();
        assertThat(statuses()).containsExactlyInAnyOrder(SigningKey.STATUS_NEXT, SigningKey.STATUS_ACTIVE);
        rotation.runSchedule();
        assertThat(statusOf(firstKid)).isEqualTo(SigningKey.STATUS_ACTIVE);

        // A day later: promoted; the old key is retired but still published.
        clock.advance(Duration.ofDays(1));
        rotation.runSchedule();
        assertThat(statusOf(firstKid)).isEqualTo(SigningKey.STATUS_RETIRED);
        assertThat(keyService.activeSigningKey().getKeyID()).isNotEqualTo(firstKid);
        assertThat(jdbc.queryForObject("select count(*) from audit_events where event_type = 'key.promoted'"
                + " and details->>'retired_kid' = ? and details->>'forced' = 'false'", Integer.class, firstKid))
                .isEqualTo(1);

        // The next day: every token it signed has expired, so it is deleted.
        clock.advance(Duration.ofDays(1));
        rotation.runSchedule();
        assertThat(jdbc.queryForObject("select count(*) from signing_keys where kid = ?", Integer.class, firstKid))
                .isZero();
        assertThat(statuses()).containsExactly(SigningKey.STATUS_ACTIVE);
    }

    @Test
    void anotherInstancesPromoteIsFollowedWithinTheRefresh() {
        String nextKid = rotation.rotate(null).kid();
        // Promote "on another instance": straight in the database, so this instance's cached key is stale.
        keyService.promote(Duration.ZERO);

        keyService.refreshActive();

        assertThat(keyService.activeSigningKey().getKeyID()).isEqualTo(nextKid);
    }

    // Helpers

    private String issue() {
        return tokens.issueAccessToken(clientId, clientId, List.of("openid"), null).value();
    }

    private static String kidOf(String token) throws Exception {
        return SignedJWT.parse(token).getHeader().getKeyID();
    }

    private List<String> publishedKids() throws Exception {
        String body = mvc.perform(get("/jwks.json")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JWKSet.parse(body).getKeys().stream().map(key -> key.getKeyID()).toList();
    }

    private String statusOf(String kid) {
        return jdbc.queryForObject("select status from signing_keys where kid = ?", String.class, kid);
    }

    private List<String> statuses() {
        return jdbc.queryForList("select status from signing_keys", String.class);
    }

    /** Runs the same step on two threads at the same moment; each outcome is its result or its exception. */
    private static List<Object> race(Callable<?> step) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        return step.call();
                    } catch (KeyRotationException e) {
                        return e;
                    }
                }));
            }
            start.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get());
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }
}
