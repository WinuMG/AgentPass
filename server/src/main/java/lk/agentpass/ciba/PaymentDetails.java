package lk.agentpass.ciba;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lk.agentpass.web.PlainText;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one payment a CIBA approval is for (Rich Authorization Requests, RFC 9396): which order, how much, to whom.
 *
 * <p>Without it, an approval says only "one payment by this agent for this user", and the words the user approved
 * ("Pay LKR 2,500 to City Pharmacy") are text nobody can check. With it, the very same values are shown on the
 * approval page, built into the binding message, signed into the token ({@code authorization_details}) and returned
 * by {@code /introspect}, so the API that takes the money can refuse any other order, amount or payee.
 *
 * <p>The field {@code authorization_details} is a JSON array with exactly one object:
 * <pre>
 * [{"type": "payment", "order_id": "ord-7f3a", "amount": 2500, "currency": "LKR", "payee": "City Pharmacy"}]
 * </pre>
 * Every field is required and nothing else is allowed. {@code amount} is whole LKR. {@code payee} follows the
 * {@link PlainText} rule, exactly as sent (it must not need trimming), so it compares letter by letter with the
 * order's payee. Anything else is refused, never cleaned up.
 *
 * @param orderId the order being paid
 * @param amount  whole LKR, 1 to {@value #MAX_AMOUNT}
 */
public record PaymentDetails(String orderId, long amount, String currency, String payee) {

    public static final String TYPE = "payment";
    /** The scope a payment approval is for. */
    public static final String SCOPE = "payments:write";
    public static final String CURRENCY = "LKR";
    public static final long MAX_AMOUNT = 10_000_000;
    static final int MAX_PAYEE_LENGTH = 60;
    static final int MAX_JSON_LENGTH = 2048;

    private static final Pattern ORDER_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Set<String> FIELDS = Set.of("type", "order_id", "amount", "currency", "payee");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The outcome of {@link #parse}. */
    public sealed interface Parsed {

        record Valid(PaymentDetails details) implements Parsed {
        }

        /** @param problem what is wrong, safe to answer (never echoes the input) */
        record Invalid(String problem) implements Parsed {
        }
    }

    /** Checks the {@code authorization_details} form field (not {@code null}). */
    public static Parsed parse(String raw) {
        if (raw.isBlank() || raw.length() > MAX_JSON_LENGTH) {
            return invalid("authorization_details must be a JSON array of at most " + MAX_JSON_LENGTH + " characters");
        }
        JsonNode array;
        try {
            array = JSON.readTree(raw);
        } catch (JacksonException e) {
            return invalid("authorization_details is not valid JSON");
        }
        if (array == null || !array.isArray() || array.size() != 1 || !array.get(0).isObject()) {
            return invalid("authorization_details must be an array with exactly one object");
        }
        JsonNode payment = array.get(0);
        for (Map.Entry<String, JsonNode> field : payment.properties()) {
            if (!FIELDS.contains(field.getKey())) {
                return invalid("authorization_details may only have " + String.join(", ", sorted()));
            }
        }
        if (!TYPE.equals(text(payment, "type"))) {
            return invalid("authorization_details type must be payment");
        }
        String orderId = text(payment, "order_id");
        if (orderId == null || !ORDER_ID.matcher(orderId).matches()) {
            return invalid("order_id must be 1 to 64 letters, digits, - or _");
        }
        JsonNode amount = payment.get("amount");
        if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong()
                || amount.longValue() < 1 || amount.longValue() > MAX_AMOUNT) {
            return invalid("amount must be a whole number of LKR from 1 to " + MAX_AMOUNT);
        }
        if (!CURRENCY.equals(text(payment, "currency"))) {
            return invalid("currency must be LKR");
        }
        String payee = text(payment, "payee");
        Optional<String> checked = payee == null ? Optional.empty() : PlainText.check(payee, MAX_PAYEE_LENGTH);
        if (checked.isEmpty() || !checked.get().equals(payee)) {
            return invalid("payee must be at most " + MAX_PAYEE_LENGTH
                    + " letters, digits, spaces and simple punctuation, without spaces around it");
        }
        return new Parsed.Valid(new PaymentDetails(orderId, amount.longValue(), CURRENCY, payee));
    }

    /** The exact words the user approves: "Pay LKR 2,500 to City Pharmacy". */
    public String bindingMessage() {
        return String.format(Locale.ROOT, "Pay %s %,d to %s", currency, amount, payee);
    }

    /** The {@code authorization_details} claim and introspection field: a one-element array, in the RFC's shape. */
    public List<Map<String, Object>> asClaim() {
        Map<String, Object> payment = new LinkedHashMap<>();
        payment.put("type", TYPE);
        payment.put("order_id", orderId);
        payment.put("amount", amount);
        payment.put("currency", currency);
        payment.put("payee", payee);
        return List.of(payment);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }

    private static List<String> sorted() {
        return FIELDS.stream().sorted().toList();
    }

    private static Parsed invalid(String problem) {
        return new Parsed.Invalid(problem);
    }
}
