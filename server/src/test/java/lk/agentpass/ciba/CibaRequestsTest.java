package lk.agentpass.ciba;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.MutableClock;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.ciba.CibaRequest.Status;
import lk.agentpass.ciba.CibaRequests.Created;
import lk.agentpass.ciba.CibaRequests.Decision;
import lk.agentpass.ciba.CibaRequests.NewRequest;
import lk.agentpass.ciba.CibaRequests.Poll;
import lk.agentpass.oauth.ClientSecrets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The approval tickets in a real Redis, with a clock the test moves: the polling rules, one-time collection, and
 * who may decide.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class CibaRequestsTest {

    private static final Duration TTL = Duration.ofMinutes(2);

    @Autowired
    private StringRedisTemplate redis;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-09T10:00:00Z"));
    private final UUID kasun = UUID.randomUUID();
    private final UUID nimal = UUID.randomUUID();
    private CibaRequests requests;

    @BeforeEach
    void setUp() {
        requests = new CibaRequests(redis, clock, TTL, Duration.ofSeconds(5), 3);
    }

    @Test
    void aTicketIsKeptByTheHashOfItsIdOnlyAndEndsWithItsLifetime() {
        Created created = create(kasun);

        assertThat(created.authReqId()).matches("[A-Za-z0-9_-]{43}");
        assertThat(created.expiresIn()).isEqualTo(120);
        assertThat(created.interval()).isEqualTo(5);
        assertThat(created.toString()).doesNotContain(created.authReqId());
        String key = CibaRequests.TICKET_PREFIX + ClientSecrets.hash(created.authReqId());
        Map<Object, Object> fields = redis.opsForHash().entries(key);
        assertThat(fields).containsEntry("status", "pending").containsEntry("userId", kasun.toString())
                .containsEntry("bindingMessage", "Pay LKR 2,500 to City Pharmacy");
        assertThat(redis.getExpire(key)).isBetween(110L, 120L);
        assertThat(redis.getExpire(CibaRequests.REQUEST_PREFIX + created.request().requestId())).isBetween(110L, 120L);
        Set<String> keys = redis.keys("ciba*");
        assertThat(keys).noneMatch(name -> name.contains(created.authReqId()));
        assertThat(fields.values()).noneMatch(value -> value.toString().contains(created.authReqId()));
        assertThat(requests.find(created.request().requestId())).hasValueSatisfying(found ->
                assertThat(found.scopes()).containsExactly("payments:write"));
    }

    @Test
    void pollingTooSoonSlowsTheAgentDownAndTheIntervalGrows() {
        Created created = create(kasun);

        assertThat(requests.poll(created.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.SlowDown.class);
        clock.advance(Duration.ofSeconds(5));
        assertThat(requests.poll(created.authReqId(), "agent-medibot-x7k2"))
                .as("the interval is 10 s now").isInstanceOf(Poll.SlowDown.class);
        clock.advance(Duration.ofSeconds(15));
        assertThat(requests.poll(created.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.Pending.class);
        clock.advance(Duration.ofSeconds(14));
        assertThat(requests.poll(created.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.SlowDown.class);
    }

    @Test
    void anApprovedTicketIsCollectedOnceAndADenialIsToldOnce() {
        Created approved = create(kasun);
        Created denied = create(kasun);
        clock.advance(Duration.ofSeconds(6));

        assertThat(requests.decide(approved.request().requestId(), kasun, true)).isEqualTo(Decision.DONE);
        assertThat(requests.decide(denied.request().requestId(), kasun, false)).isEqualTo(Decision.DONE);
        assertThat(requests.find(approved.request().requestId()))
                .hasValueSatisfying(found -> assertThat(found.status()).isEqualTo(Status.APPROVED));

        assertThat(requests.poll(approved.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.Approved.class);
        assertThat(requests.poll(approved.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.Expired.class);
        assertThat(requests.poll(denied.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.Denied.class);
        assertThat(requests.poll(denied.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.Expired.class);
    }

    @Test
    void anotherAgentCannotPollAndAnUnknownTicketHasExpired() {
        Created created = create(kasun);
        clock.advance(Duration.ofSeconds(6));

        assertThat(requests.poll(created.authReqId(), "agent-other-abcd")).isInstanceOf(Poll.OtherClient.class);
        assertThat(requests.poll("not-a-ticket", "agent-medibot-x7k2")).isInstanceOf(Poll.Expired.class);
        assertThat(requests.poll(created.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.Pending.class);
    }

    @Test
    void onlyTheUserAskedCanDecideAndOnlyOnce() {
        Created created = create(kasun);
        String id = created.request().requestId();

        assertThat(requests.decide(id, nimal, true)).isEqualTo(Decision.GONE);
        assertThat(requests.decide("unknown", kasun, true)).isEqualTo(Decision.GONE);
        assertThat(requests.decide(id, kasun, false)).isEqualTo(Decision.DONE);
        assertThat(requests.decide(id, kasun, true)).isEqualTo(Decision.ALREADY_DECIDED);
        assertThat(requests.find(id)).hasValueSatisfying(found ->
                assertThat(found.status()).isEqualTo(Status.DENIED));
    }

    @Test
    void theInboxShowsOnlyMyPendingRequestsNewestFirstAndCapsThem() {
        Created first = create(kasun);
        clock.advance(Duration.ofSeconds(1));
        Created second = create(kasun);
        clock.advance(Duration.ofSeconds(1));
        Created decided = create(kasun);
        create(nimal);
        requests.decide(decided.request().requestId(), kasun, false);

        assertThat(requests.pendingFor(kasun)).extracting(CibaRequest::requestId)
                .containsExactly(second.request().requestId(), first.request().requestId());

        create(kasun);
        assertThat(requests.create(ask(kasun))).as("three pending at most").isEmpty();

        clock.advance(TTL);
        assertThat(requests.pendingFor(kasun)).as("ended by the clock").isEmpty();
        assertThat(requests.create(ask(kasun))).as("ended ones no longer count").isPresent();
    }

    @Test
    void redisEndsAnUnansweredTicketByItself() throws InterruptedException {
        CibaRequests shortLived = new CibaRequests(redis, clock, Duration.ofSeconds(1), Duration.ofSeconds(5), 3);
        Created created = shortLived.create(ask(kasun)).orElseThrow();
        String id = created.request().requestId();

        Thread.sleep(1300);

        assertThat(shortLived.poll(created.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.Expired.class);
        assertThat(shortLived.find(id)).isEmpty();
        assertThat(shortLived.decide(id, kasun, true)).isEqualTo(Decision.GONE);
        assertThat(redis.hasKey(CibaRequests.TICKET_PREFIX + ClientSecrets.hash(created.authReqId()))).isFalse();
    }

    @Test
    void removingEndsTheTicketEverywhere() {
        Created created = create(kasun);

        requests.remove(created.request());

        assertThat(requests.find(created.request().requestId())).isEmpty();
        assertThat(requests.pendingFor(kasun)).isEmpty();
        assertThat(requests.poll(created.authReqId(), "agent-medibot-x7k2")).isInstanceOf(Poll.Expired.class);
    }

    private Created create(UUID user) {
        return requests.create(ask(user)).orElseThrow();
    }

    private static NewRequest ask(UUID user) {
        return new NewRequest("agent-medibot-x7k2", UUID.randomUUID(), 1, user, UUID.randomUUID(),
                List.of("payments:write"), "https://mcp.medibot.local", "Pay LKR 2,500 to City Pharmacy");
    }
}
