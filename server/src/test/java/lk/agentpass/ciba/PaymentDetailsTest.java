package lk.agentpass.ciba;

import static org.assertj.core.api.Assertions.assertThat;

import lk.agentpass.ciba.ApprovalDetails.Parsed.Invalid;
import lk.agentpass.ciba.ApprovalDetails.Parsed.Valid;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The one payment a CIBA approval is for (RFC 9396): exactly one object of a fixed shape, refused rather than
 * cleaned up, so the values the user approves are the values the token carries.
 */
class PaymentDetailsTest {

    @Test
    void aPaymentIsReadAndBecomesTheWordsTheUserApproves() {
        ApprovalDetails.Parsed parsed = ApprovalDetails.parse("""
                [{"type": "payment", "order_id": "ord-7f3a", "amount": 2500, "currency": "LKR",
                  "payee": "City Pharmacy"}]""");

        assertThat(parsed).isInstanceOfSatisfying(Valid.class, valid -> {
            assertThat(valid.details()).isEqualTo(new PaymentDetails("ord-7f3a", 2500, "LKR", "City Pharmacy"));
            assertThat(valid.details().bindingMessage()).isEqualTo("Pay LKR 2,500 to City Pharmacy");
            assertThat(valid.details().asClaim()).singleElement().satisfies(claim -> assertThat(claim)
                    .containsEntry("type", "payment").containsEntry("order_id", "ord-7f3a")
                    .containsEntry("amount", 2500L).containsEntry("currency", "LKR")
                    .containsEntry("payee", "City Pharmacy"));
        });
    }

    @Test
    void theWordsMatchWhatTheMediBotAgentWrites() {
        // medibot/agent/ciba.py: f"Pay LKR {amount_lkr:,} to {payee}"
        assertThat(new PaymentDetails("o", 1_234_567, "LKR", "Lab").bindingMessage())
                .isEqualTo("Pay LKR 1,234,567 to Lab");
        assertThat(new PaymentDetails("o", 900, "LKR", "Lab").bindingMessage()).isEqualTo("Pay LKR 900 to Lab");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // not one object in an array
        "{\"type\": \"payment\"}",
        "[]",
        "[1]",
        "not json",
        // two payments in one approval
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\"A\"},"
                + "{\"type\":\"payment\",\"order_id\":\"b\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\"B\"}]",
        // a field nobody checks could mean anything
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\"A\",\"note\":\"x\"}]",
        // wrong type, currency, missing field
        "[{\"type\":\"refund\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\"A\"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"USD\",\"payee\":\"A\"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"LKR\"}]",
        // amounts that are not a whole, positive, sane number
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":0,\"currency\":\"LKR\",\"payee\":\"A\"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":-5,\"currency\":\"LKR\",\"payee\":\"A\"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":25.5,\"currency\":\"LKR\",\"payee\":\"A\"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":\"2500\",\"currency\":\"LKR\",\"payee\":\"A\"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":10000001,\"currency\":\"LKR\",\"payee\":\"A\"}]",
        // an order id or payee that could hide something
        "[{\"type\":\"payment\",\"order_id\":\"a b\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\"A\"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\"<b>A</b>\"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\" A \"}]",
        "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\"A\\nB\"}]"
    })
    void anythingElseIsRefusedNeverCleanedUp(String raw) {
        assertThat(ApprovalDetails.parse(raw)).isInstanceOf(Invalid.class);
    }

    @Test
    void theProblemNeverRepeatsTheInput() {
        ApprovalDetails.Parsed parsed = ApprovalDetails.parse(
                "[{\"type\":\"payment\",\"order_id\":\"a\",\"amount\":1,\"currency\":\"LKR\",\"payee\":\"<script>\"}]");

        assertThat(parsed).isInstanceOfSatisfying(Invalid.class,
                invalid -> assertThat(invalid.problem()).doesNotContain("<script>"));
    }
}
