package lk.agentpass.ciba;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lk.agentpass.web.PlainText;
import tools.jackson.databind.JsonNode;

/**
 * The one payment a CIBA approval is for: which order, how much, to whom ({@link ApprovalDetails}).
 *
 * <pre>
 * {"type": "payment", "order_id": "ord-7f3a", "amount": 2500, "currency": "LKR", "payee": "City Pharmacy"}
 * </pre>
 * Every field is required and nothing else is allowed. {@code amount} is whole LKR. {@code payee} follows the
 * {@link PlainText} rule, exactly as sent (it must not need trimming), so it compares letter by letter with the
 * order's payee. Anything else is refused, never cleaned up.
 *
 * @param orderId the order being paid
 * @param amount  whole LKR, 1 to {@value #MAX_AMOUNT}
 */
public record PaymentDetails(String orderId, long amount, String currency, String payee) implements ApprovalDetails {

    public static final String TYPE = "payment";
    /** The scope a payment approval is for. */
    public static final String SCOPE = "payments:write";
    public static final String CURRENCY = "LKR";
    public static final long MAX_AMOUNT = 10_000_000;
    static final int MAX_PAYEE_LENGTH = 60;

    private static final Pattern ORDER_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Set<String> FIELDS = Set.of("type", "order_id", "amount", "currency", "payee");

    /** Checks an object whose {@code type} is {@value #TYPE}. */
    static Parsed read(JsonNode payment) {
        Optional<Parsed> unknown = DetailsJson.unknownField(payment, FIELDS);
        if (unknown.isPresent()) {
            return unknown.get();
        }
        String orderId = DetailsJson.text(payment, "order_id");
        if (orderId == null || !ORDER_ID.matcher(orderId).matches()) {
            return DetailsJson.invalid("order_id must be 1 to 64 letters, digits, - or _");
        }
        JsonNode amount = payment.get("amount");
        if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong()
                || amount.longValue() < 1 || amount.longValue() > MAX_AMOUNT) {
            return DetailsJson.invalid("amount must be a whole number of LKR from 1 to " + MAX_AMOUNT);
        }
        if (!CURRENCY.equals(DetailsJson.text(payment, "currency"))) {
            return DetailsJson.invalid("currency must be LKR");
        }
        String payee = DetailsJson.text(payment, "payee");
        Optional<String> checked = payee == null ? Optional.empty() : PlainText.check(payee, MAX_PAYEE_LENGTH);
        if (checked.isEmpty() || !checked.get().equals(payee)) {
            return DetailsJson.invalid("payee must be at most " + MAX_PAYEE_LENGTH
                    + " letters, digits, spaces and simple punctuation, without spaces around it");
        }
        return new Parsed.Valid(new PaymentDetails(orderId, amount.longValue(), CURRENCY, payee));
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String scope() {
        return SCOPE;
    }

    /** "Pay LKR 2,500 to City Pharmacy". */
    @Override
    public String bindingMessage() {
        return String.format(Locale.ROOT, "Pay %s %,d to %s", currency, amount, payee);
    }

    @Override
    public Map<String, Object> fields() {
        Map<String, Object> payment = new LinkedHashMap<>();
        payment.put("type", TYPE);
        payment.put("order_id", orderId);
        payment.put("amount", amount);
        payment.put("currency", currency);
        payment.put("payee", payee);
        return payment;
    }
}
