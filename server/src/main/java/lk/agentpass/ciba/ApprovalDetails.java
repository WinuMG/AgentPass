package lk.agentpass.ciba;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * The one action a CIBA approval is for (Rich Authorization Requests, RFC 9396), for example a payment (which
 * order, how much, to whom) or a booking (which doctor, when).
 *
 * <p>Without it, an approval says only "one action by this agent for this user", and the words the user approved
 * ("Pay LKR 2,500 to City Pharmacy") are text nobody can check. With it, the very same values are shown on the
 * approval page, built into the binding message, signed into the token ({@code authorization_details}), and compared
 * with what the API is about to do ({@code admission.ToolAuthorizationService}).
 *
 * <p>Each kind of action is one record that knows its fields, its scope and its sentence. Two approvals are for the
 * same action when the records are equal. A kind refuses everything it does not know, and never cleans up a value.
 */
public sealed interface ApprovalDetails permits PaymentDetails, AppointmentDetails {

    /** Limits what is parsed; a real one is about 150 characters. */
    int MAX_JSON_LENGTH = 2048;

    /** The {@code type} field: {@code payment} or {@code appointment}. */
    String type();

    /** The scope an approval of this kind is for. */
    String scope();

    /** The exact words the user approves. */
    String bindingMessage();

    /** All fields, {@code type} first, as they go into the token. */
    Map<String, Object> fields();

    /** The {@code authorization_details} claim and introspection field: a one-element array, in the RFC's shape. */
    default List<Map<String, Object>> asClaim() {
        return List.of(fields());
    }

    /** The outcome of {@link #parse}. */
    sealed interface Parsed {

        record Valid(ApprovalDetails details) implements Parsed {
        }

        /** @param problem what is wrong, safe to answer (never echoes the input) */
        record Invalid(String problem) implements Parsed {
        }
    }

    /** True when an approval for this scope must say exactly what it is for. */
    static boolean areNeededFor(String scope) {
        return PaymentDetails.SCOPE.equals(scope) || AppointmentDetails.SCOPE.equals(scope);
    }

    /** Checks the {@code authorization_details} form field (not {@code null}): an array with exactly one object. */
    static Parsed parse(String raw) {
        if (raw.isBlank() || raw.length() > MAX_JSON_LENGTH) {
            return DetailsJson.invalid("authorization_details must be a JSON array of at most " + MAX_JSON_LENGTH
                    + " characters");
        }
        JsonNode array;
        try {
            array = DetailsJson.MAPPER.readTree(raw);
        } catch (JacksonException e) {
            return DetailsJson.invalid("authorization_details is not valid JSON");
        }
        if (array == null || !array.isArray() || array.size() != 1) {
            return DetailsJson.invalid("authorization_details must be an array with exactly one object");
        }
        return parseOne(array.get(0));
    }

    /** Checks one object: what an approval is for, or what an API is about to do. */
    static Parsed parseOne(JsonNode object) {
        if (object == null || !object.isObject()) {
            return DetailsJson.invalid("authorization_details must be an array with exactly one object");
        }
        return switch (DetailsJson.text(object, "type")) {
            case PaymentDetails.TYPE -> PaymentDetails.read(object);
            case AppointmentDetails.TYPE -> AppointmentDetails.read(object);
            case null, default -> DetailsJson.invalid("authorization_details type must be payment or appointment");
        };
    }

    /** The details in a checked token ({@code null} when it has none); empty for none, or for any unknown shape. */
    static Optional<ApprovalDetails> ofClaim(List<Map<String, Object>> claim) {
        if (claim == null || claim.size() != 1) {
            return Optional.empty();
        }
        return parseOne(DetailsJson.MAPPER.valueToTree(claim.getFirst())) instanceof Parsed.Valid valid
                ? Optional.of(valid.details()) : Optional.empty();
    }
}
