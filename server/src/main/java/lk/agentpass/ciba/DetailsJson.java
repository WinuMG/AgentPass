package lk.agentpass.ciba;

import java.util.Optional;
import java.util.Set;
import lk.agentpass.ciba.ApprovalDetails.Parsed;
import lk.agentpass.web.PlainText;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What every kind of {@link ApprovalDetails} needs to read its JSON strictly. */
final class DetailsJson {

    static final JsonMapper MAPPER = JsonMapper.builder().build();

    private DetailsJson() {
    }

    /** The field's text, or {@code null} when it is missing or not text. */
    static String text(JsonNode object, String field) {
        JsonNode value = object.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }

    /** Whether a person can be shown this text exactly as it was sent: {@link PlainText}, and nothing to trim. */
    static boolean isPlain(String text, int maxLength) {
        return text != null && PlainText.check(text, maxLength).filter(text::equals).isPresent();
    }

    /** The problem when the object has a field that this kind does not know, so nobody would check it. */
    static Optional<Parsed> unknownField(JsonNode object, Set<String> known) {
        return known.containsAll(object.propertyNames()) ? Optional.empty()
                : Optional.of(invalid("authorization_details may only have "
                        + String.join(", ", known.stream().sorted().toList())));
    }

    static Parsed invalid(String problem) {
        return new Parsed.Invalid(problem);
    }
}
