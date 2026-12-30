package lk.agentpass.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.policy.PolicyEvaluator.Opinion;
import lk.agentpass.policy.PolicyEvaluator.Verdict;
import lk.agentpass.policy.PolicyRule.Effect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** Each kind of policy, how they combine, and what broken settings do (test T03 of the v1.1 plan). */
class PolicyEvaluatorTest {

    private static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");
    private static final Set<String> BOOK = Set.of("book_appointment");
    /** 10:00 in Colombo. */
    private static final Instant TEN = Instant.parse("2027-01-11T04:30:00Z");

    private static final PolicyRule FORBIDS = new ScopeRestriction(Set.of("appointments:book"));
    private static final PolicyRule ASKS = new ActionApproval(BOOK);
    private static final PolicyRule OPEN = new TimeWindow(BOOK, LocalTime.of(8, 0), LocalTime.of(18, 0), COLOMBO);

    private final PolicyEvaluator evaluator = new PolicyEvaluator();

    private static PolicyCall booking(Instant at) {
        return new PolicyCall("book_appointment", "appointments:book", at);
    }

    private static AppliedPolicy policy(PolicyRule rule) {
        PolicyType type = switch (rule) {
            case ScopeRestriction scopes -> PolicyType.SCOPE_RESTRICTION;
            case TimeWindow window -> PolicyType.TIME_WINDOW;
            case ActionApproval approval -> PolicyType.ACTION_APPROVAL;
            case UnreadableRule unreadable -> PolicyType.TIME_WINDOW;
        };
        return new AppliedPolicy(UUID.randomUUID(), rule.reasonCode(), type, rule);
    }

    private Verdict ask(PolicyRule... rules) {
        return evaluator.evaluate(List.of(rules).stream().map(PolicyEvaluatorTest::policy).toList(), booking(TEN));
    }

    // Together

    @Test
    void withoutAPolicyNothingIsAgainstIt() {
        assertThat(ask().effect()).isEqualTo(Effect.ALLOW);
        assertThat(ask().deciding()).isEmpty();
        assertThat(ask(OPEN).effect()).isEqualTo(Effect.ALLOW);
        assertThat(ask(OPEN).deciding()).as("an open window decides nothing").isEmpty();
    }

    @Test
    void denyWinsOverApprovalAndApprovalWinsOverAllowInAnyOrder() {
        for (Verdict verdict : List.of(ask(OPEN, ASKS, FORBIDS), ask(FORBIDS, ASKS, OPEN), ask(ASKS, FORBIDS, OPEN),
                ask(ASKS, FORBIDS))) {
            assertThat(verdict.effect()).isEqualTo(Effect.DENY);
            assertThat(verdict.deciding().orElseThrow().policy().rule()).isEqualTo(FORBIDS);
        }
        for (Verdict verdict : List.of(ask(OPEN, ASKS), ask(ASKS, OPEN))) {
            assertThat(verdict.effect()).isEqualTo(Effect.REQUIRE_APPROVAL);
            assertThat(verdict.deciding().orElseThrow().policy().rule()).isEqualTo(ASKS);
        }
    }

    @Test
    void whenSeveralAgreeTheFirstIsNamedAndEveryOpinionIsKept() {
        AppliedPolicy first = policy(FORBIDS);
        AppliedPolicy second = policy(new ScopeRestriction(Set.of("appointments:book", "medicine:order")));

        Verdict verdict = evaluator.evaluate(List.of(policy(OPEN), first, second), booking(TEN));

        assertThat(verdict.deciding()).contains(new Opinion(first, Effect.DENY));
        assertThat(verdict.opinions()).extracting(Opinion::effect).containsExactly(Effect.ALLOW, Effect.DENY,
                Effect.DENY);
    }

    // One by one

    @Test
    void aRuleOnlyLooksAtWhatItNames() {
        PolicyCall search = new PolicyCall("search_doctors", "doctors:read", Instant.EPOCH);

        assertThat(FORBIDS.effectOn(search)).isEqualTo(Effect.ALLOW);
        assertThat(ASKS.effectOn(search)).isEqualTo(Effect.ALLOW);
        assertThat(OPEN.effectOn(search)).as("at night, but not a booking").isEqualTo(Effect.ALLOW);
    }

    @ParameterizedTest
    @CsvSource({
        // The start counts, the end does not. In Colombo it is 5 h 30 min later than in these times.
        "2027-01-11T02:29:59Z, DENY", "2027-01-11T02:30:00Z, ALLOW",
        "2027-01-11T12:29:59Z, ALLOW", "2027-01-11T12:30:00Z, DENY",
        "2027-01-11T18:30:00Z, DENY"})
    void bookingsFrom8To18InColombo(Instant at, Effect effect) {
        assertThat(OPEN.effectOn(booking(at))).isEqualTo(effect);
    }

    @ParameterizedTest
    @CsvSource({"21:59:59, DENY", "22:00:00, ALLOW", "23:59:59, ALLOW", "00:00:00, ALLOW", "05:59:59, ALLOW",
        "06:00:00, DENY", "12:00:00, DENY"})
    void aWindowCanPassMidnight(String time, Effect effect) {
        PolicyRule night = new TimeWindow(BOOK, LocalTime.of(22, 0), LocalTime.of(6, 0), ZoneId.of("UTC"));

        assertThat(night.effectOn(booking(Instant.parse("2027-01-11T" + time + "Z")))).isEqualTo(effect);
    }

    @Test
    void theHoursFollowSummerTime() {
        ZoneId zone = ZoneId.of("Europe/London");
        PolicyRule london = new TimeWindow(BOOK, LocalTime.of(8, 0), LocalTime.of(18, 0), zone);

        assertThat(london.effectOn(booking(Instant.parse("2027-01-11T07:30:00Z")))).isEqualTo(Effect.DENY);
        assertThat(london.effectOn(booking(Instant.parse("2027-07-12T07:30:00Z")))).isEqualTo(Effect.ALLOW);
    }

    @Test
    void aWindowWithoutLengthMakesNoSense() {
        assertThatThrownBy(() -> new TimeWindow(BOOK, LocalTime.NOON, LocalTime.NOON, COLOMBO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // Settings

    @Test
    void goodSettingsBecomeTheirRule() {
        assertThat(read(PolicyType.SCOPE_RESTRICTION, "{\"scopes\":[\"appointments:book\"]}"))
                .isEqualTo(new PolicyConfig.Read.Valid(FORBIDS));
        assertThat(read(PolicyType.ACTION_APPROVAL, "{\"actions\":[\"book_appointment\"]}"))
                .isEqualTo(new PolicyConfig.Read.Valid(ASKS));
        assertThat(read(PolicyType.TIME_WINDOW, "{\"actions\":[\"book_appointment\"],\"start\":\"08:00\","
                + "\"end\":\"18:00\",\"timeZone\":\"Asia/Colombo\"}")).isEqualTo(new PolicyConfig.Read.Valid(OPEN));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "SCOPE_RESTRICTION | {}                                                      | scopes",
        "SCOPE_RESTRICTION | {\"scopes\":[]}                                         | scopes",
        "SCOPE_RESTRICTION | {\"scopes\":\"medicine:order\"}                         | scopes",
        "SCOPE_RESTRICTION | {\"scopes\":[7]}                                        | scopes",
        "SCOPE_RESTRICTION | {\"scopes\":[\"a\",\"a\"]}                              | scopes",
        "SCOPE_RESTRICTION | {\"scopes\":[\"medicine:order\"],\"except\":\"night\"}  | config",
        "SCOPE_RESTRICTION | []                                                      | config",
        "ACTION_APPROVAL   | {\"actions\":[\"order_medicine\"]}                      | actions",
        "ACTION_APPROVAL   | {\"scopes\":[\"appointments:book\"]}                    | actions",
        "TIME_WINDOW       | {\"actions\":[\"pay\"],\"start\":\"8:00\",\"end\":\"18:00\",\"timeZone\":\"UTC\"} | start",
        "TIME_WINDOW       | {\"actions\":[\"pay\"],\"start\":\"08:00\",\"end\":\"24:00\",\"timeZone\":\"UTC\"} | end",
        "TIME_WINDOW       | {\"actions\":[\"pay\"],\"start\":\"08:00\",\"end\":\"08:00\",\"timeZone\":\"UTC\"} | end",
        "TIME_WINDOW | {\"actions\":[\"pay\"],\"start\":\"08:00\",\"end\":\"18:00\",\"timeZone\":\"Mars\"} | timeZone",
        "TIME_WINDOW       | {\"actions\":[\"pay\"],\"start\":\"08:00\",\"end\":\"18:00\"} | timeZone",
        "TIME_WINDOW       | {\"start\":\"08:00\",\"end\":\"18:00\",\"timeZone\":\"UTC\"} | actions"})
    void brokenSettingsSayWhatIsWrong(PolicyType type, String config, String field) {
        assertThat(read(type, config)).isInstanceOfSatisfying(PolicyConfig.Read.Invalid.class,
                invalid -> assertThat(invalid.problems()).containsKey(field));
    }

    /** A rule nobody can read may have been a "no": it stops everything, also what it never named. */
    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "null", "{\"actions\":[\"book_appointment\"],\"start\":\"25:00\"}"})
    void aPolicyThatCannotBeReadDeniesEverything(String config) {
        Policy broken = new Policy(UUID.randomUUID(), "Hours", PolicyType.TIME_WINDOW,
                JsonMapper.shared().readTree(config), true, List.of(), true, 0, TEN, TEN);

        assertThat(broken.readable()).isFalse();
        assertThat(ask(ASKS, broken.rule()).effect()).isEqualTo(Effect.DENY);
        assertThat(broken.rule().effectOn(new PolicyCall("search_doctors", "doctors:read", TEN)))
                .isEqualTo(Effect.DENY);
        assertThat(broken.rule().reasonCode()).isEqualTo("policy_unreadable");
    }

    private static PolicyConfig.Read read(PolicyType type, String config) {
        return PolicyConfig.read(type, JsonMapper.shared().readTree(config));
    }
}
