package lk.agentpass.ciba;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import lk.agentpass.ciba.ApprovalDetails.Parsed.Invalid;
import lk.agentpass.ciba.ApprovalDetails.Parsed.Valid;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The one booking a CIBA approval is for: one fixed shape, refused rather than cleaned up. */
class AppointmentDetailsTest {

    private static final String GOOD = "{\"type\":\"appointment\",\"doctor_id\":\"dr-perera\","
            + "\"doctor\":\"Dr. Anil Perera\",\"starts_at\":\"2027-01-11T10:00:00+05:30\"}";
    private static final AppointmentDetails PERERA = new AppointmentDetails("dr-perera", "Dr. Anil Perera",
            OffsetDateTime.parse("2027-01-11T10:00:00+05:30"));

    @Test
    void aBookingIsReadAndBecomesTheWordsTheUserApproves() {
        assertThat(ApprovalDetails.parse("[" + GOOD + "]")).isEqualTo(new Valid(PERERA));
        assertThat(PERERA.bindingMessage()).isEqualTo("Book Dr. Anil Perera on 11 Jan 2027 at 10:00");
        assertThat(PERERA.scope()).isEqualTo("appointments:book");
        // Into the token and back again: still the same booking.
        assertThat(ApprovalDetails.ofClaim(PERERA.asClaim())).contains(PERERA);
    }

    /** MediBot writes the same words (medibot/agent/ciba.py) and is tested against the same file. */
    @Test
    void theWordsAreTheOnesMediBotWrites() throws Exception {
        JsonNode examples = JsonMapper.shared()
                .readTree(Files.readString(Path.of("../tests/contracts/approval-details.json"))).get("examples");

        assertThat(examples).hasSizeGreaterThanOrEqualTo(4).allSatisfy(example -> assertThat(
                ApprovalDetails.parseOne(example.get("details"))).isInstanceOfSatisfying(Valid.class, valid -> {
                    assertThat(valid.details().bindingMessage()).isEqualTo(example.get("words").asString());
                    assertThat(valid.details().scope()).isEqualTo(example.get("scope").asString());
                }));
    }

    @Test
    void anotherDoctorOrAnotherTimeIsAnotherBooking() {
        assertThat(PERERA).isNotEqualTo(
                new AppointmentDetails("dr-silva", "Dr. Anil Perera", PERERA.startsAt()));
        assertThat(PERERA).isNotEqualTo(
                new AppointmentDetails("dr-perera", "Dr. Ruwan Silva", PERERA.startsAt()));
        assertThat(PERERA).isNotEqualTo(
                new AppointmentDetails("dr-perera", "Dr. Anil Perera", PERERA.startsAt().plusMinutes(30)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "2027-01-11T10:00", "2027-01-11T10:00:00", "2027-01-11 10:00:00+05:30", "2027-01-11T10:00:00Z",
        "2027-01-11T10:00:00.5+05:30", "2027-02-30T10:00:00+05:30", "2027-1-11T10:00:00+05:30",
        "2027-01-11T24:00:00+05:30", "2027-01-11T10:00:00+0530", " 2027-01-11T10:00:00+05:30", "tomorrow", "",
        // The person sees 10:00 and would never see these seconds.
        "2027-01-11T10:00:59+05:30"})
    void aTimeWrittenInAnotherWayIsRefused(String time) {
        assertThat(ApprovalDetails.parse("[" + GOOD.replace("2027-01-11T10:00:00+05:30", time) + "]"))
                .isInstanceOfSatisfying(Invalid.class, invalid -> assertThat(invalid.problem())
                        .contains("starts_at"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "\"dr-perera\"            | \"dr perera\"             | doctor_id",
        "\"dr-perera\"            | 7                         | doctor_id",
        "\"Dr. Anil Perera\"      | \" Dr. Anil Perera\"      | doctor must",
        "\"Dr. Anil Perera\"      | \"<b>Dr. Anil Perera</b>\"| doctor must",
        "\"Dr. Anil Perera\"      | null                      | doctor must",
        "\"starts_at\"            | \"begins_at\"             | may only have",
        "\"type\":\"appointment\" | \"type\":\"surgery\"      | type must be payment or appointment",
        "\"type\":\"appointment\" | \"type\":\"payment\"      | may only have"})
    void aStrangeBookingIsRefused(String good, String bad, String problem) {
        assertThat(ApprovalDetails.parse("[" + GOOD.replace(good.strip(), bad.strip()) + "]"))
                .isInstanceOfSatisfying(Invalid.class, invalid -> assertThat(invalid.problem()).contains(problem));
    }

    @Test
    void aBookingAndAPaymentNeedTheirDetailsInTheApproval() {
        assertThat(ApprovalDetails.areNeededFor("appointments:book")).isTrue();
        assertThat(ApprovalDetails.areNeededFor("payments:write")).isTrue();
        assertThat(ApprovalDetails.areNeededFor("doctors:read")).isFalse();
    }
}
