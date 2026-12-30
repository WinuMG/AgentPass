package lk.agentpass.ciba;

import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * The one booking a CIBA approval is for: which doctor, when ({@link ApprovalDetails}).
 *
 * <pre>
 * {"type": "appointment", "doctor_id": "dr-perera", "doctor": "Dr. Anil Perera",
 *  "starts_at": "2027-01-11T10:00:00+05:30"}
 * </pre>
 * Every field is required and nothing else is allowed. The time is the clinic's own, written in exactly this way, and
 * a whole minute: the person sees hours and minutes, so nothing they cannot see may be in it.
 *
 * @param doctorId the clinic's id of the doctor
 * @param doctor   the doctor's name, as the person reads it
 */
public record AppointmentDetails(String doctorId, String doctor, OffsetDateTime startsAt) implements ApprovalDetails {

    public static final String TYPE = "appointment";
    /** The scope a booking approval is for. */
    public static final String SCOPE = "appointments:book";
    static final int MAX_DOCTOR_LENGTH = 60;

    private static final Pattern DOCTOR_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Set<String> FIELDS = Set.of("type", "doctor_id", "doctor", "starts_at");
    private static final DateTimeFormatter EXACT = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter WORDS = DateTimeFormatter.ofPattern("d MMM uuuu 'at' HH:mm",
            Locale.ENGLISH);

    /** Checks an object whose {@code type} is {@value #TYPE}. */
    static Parsed read(JsonNode booking) {
        Optional<Parsed> unknown = DetailsJson.unknownField(booking, FIELDS);
        if (unknown.isPresent()) {
            return unknown.get();
        }
        String doctorId = DetailsJson.text(booking, "doctor_id");
        if (doctorId == null || !DOCTOR_ID.matcher(doctorId).matches()) {
            return DetailsJson.invalid("doctor_id must be 1 to 64 letters, digits, - or _");
        }
        String doctor = DetailsJson.text(booking, "doctor");
        if (!DetailsJson.isPlain(doctor, MAX_DOCTOR_LENGTH)) {
            return DetailsJson.invalid("doctor must be at most " + MAX_DOCTOR_LENGTH
                    + " letters, digits, spaces and simple punctuation, without spaces around it");
        }
        return time(DetailsJson.text(booking, "starts_at"))
                .<Parsed>map(startsAt -> new Parsed.Valid(new AppointmentDetails(doctorId, doctor, startsAt)))
                .orElseGet(() -> DetailsJson.invalid("starts_at must be a time like 2027-01-11T10:00:00+05:30"));
    }

    private static Optional<OffsetDateTime> time(String text) {
        if (text == null) {
            return Optional.empty();
        }
        try {
            OffsetDateTime time = OffsetDateTime.parse(text, EXACT);
            return time.getSecond() == 0 && time.format(EXACT).equals(text) ? Optional.of(time) : Optional.empty();
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String scope() {
        return SCOPE;
    }

    /** "Book Dr. Anil Perera on 11 Jan 2027 at 10:00". */
    @Override
    public String bindingMessage() {
        return "Book " + doctor + " on " + startsAt.format(WORDS);
    }

    /** The time exactly as it was sent: {@code 2027-01-11T10:00:00+05:30}. */
    String startsAtText() {
        return startsAt.format(EXACT);
    }

    @Override
    public Map<String, Object> fields() {
        Map<String, Object> booking = new LinkedHashMap<>();
        booking.put("type", TYPE);
        booking.put("doctor_id", doctorId);
        booking.put("doctor", doctor);
        booking.put("starts_at", startsAtText());
        return booking;
    }
}
