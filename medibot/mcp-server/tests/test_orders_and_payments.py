"""order_medicine and pay (Day 41): the server prices every order, and a payment needs a live, one-time CIBA
approval for exactly that order's amount and payee. AgentPass's /introspect is faked
(conftest.FakeAgentPassApi) with its real single-use rule."""

from __future__ import annotations

import threading

import jwt
import pytest
from conftest import AGENT, KASUN, NIMAL, NOW, call, result_of

from data import MAX_UNPAID_ORDERS, PAYEE, OrderError

PARACETAMOL = "paracetamol 500mg (10)"
INHALER = "salbutamol inhaler"


def order(client, make_token, items, sub=KASUN) -> dict:
    return result_of(
        call(client, make_token(scope="medicine:order", sub=sub), "order_medicine", {"items": items})
    )


def approved(order: dict, **changes) -> list[dict]:
    """The payment the person approved on their phone (RFC 9396), exactly as AgentPass signs it."""
    payment = {"type": "payment", "order_id": order["id"], "amount": order["total_lkr"], "currency": "LKR"}
    payment["payee"] = order["payee"]
    payment.update(changes)
    return [payment]


def payment_token(make_token, order: dict | None = None, **changes) -> str:
    """What AgentPass gives an agent after the person approved paying `order` on their phone (CIBA)."""
    claims = {"scope": "payments:write", "single_use": True}
    if order is not None:
        claims["authorization_details"] = approved(order)
    claims.update(changes)
    return make_token(**claims)


def pay(client, token, order_id, amount, payee=PAYEE, request_id=1) -> dict:
    return result_of(
        call(client, token, "pay", {"order_id": order_id, "amount": amount, "payee": payee}, request_id)
    )


# order_medicine


def test_an_order_is_priced_by_the_server_for_the_tokens_person(client, make_token, store):
    placed = order(
        client,
        make_token,
        [{"name": "Paracetamol 500mg (10)", "quantity": 2}, {"name": INHALER, "quantity": 1}],
    )

    assert placed["patient"] == KASUN
    assert placed["ordered_by"] == AGENT
    assert placed["total_lkr"] == 2 * 120 + 1450
    assert placed["payee"] == PAYEE
    assert placed["status"] == "awaiting_payment"
    assert placed["id"].startswith("ord-") and len(placed["id"]) == 36
    assert store.orders[0]["id"] == placed["id"]


def test_the_same_medicine_twice_is_one_line(client, make_token):
    placed = order(
        client, make_token, [{"name": PARACETAMOL, "quantity": 2}, {"name": PARACETAMOL, "quantity": 3}]
    )

    assert placed["items"] == [{"name": PARACETAMOL, "quantity": 5, "unit_price_lkr": 120}]


@pytest.mark.parametrize(
    "items, reason",
    [
        ([{"name": "morphine", "quantity": 1}], "Unknown medicine"),
        ([{"name": PARACETAMOL, "quantity": 0}], "quantity"),
        ([{"name": PARACETAMOL, "quantity": 11}], "quantity"),
        ([{"name": PARACETAMOL, "quantity": "2"}], "quantity"),
        ([{"name": PARACETAMOL, "quantity": 1.5}], "quantity"),
        ([{"name": PARACETAMOL, "quantity": True}], "quantity"),
        ([{"name": PARACETAMOL, "quantity": 6}, {"name": PARACETAMOL, "quantity": 6}], "between 1 and 10"),
        # The AI cannot set its own price.
        ([{"name": PARACETAMOL, "quantity": 1, "unit_price_lkr": 1}], "unit_price_lkr"),
        ([], "items"),
        ([{"name": PARACETAMOL, "quantity": 1}] * 11, "items"),
        ([{"name": "x" * 101, "quantity": 1}], "name"),
    ],
)
def test_impossible_orders_are_refused(client, make_token, store, items, reason):
    answer = order(client, make_token, items)

    assert reason in answer["error"]
    assert store.orders == []


def test_a_program_cannot_order_for_anyone(client, make_token, store, api):
    response = call(
        client,
        make_token(scope="medicine:order", sub=AGENT, act=None),
        "order_medicine",
        {"items": [{"name": PARACETAMOL, "quantity": 1}]},
    )

    assert response.status_code == 403
    assert store.orders == []
    assert api.reports[0]["reason"] == "no_person"


def test_unpaid_orders_are_capped(client, make_token, store):
    for _ in range(MAX_UNPAID_ORDERS):
        order(client, make_token, [{"name": PARACETAMOL, "quantity": 1}])

    answer = order(client, make_token, [{"name": PARACETAMOL, "quantity": 1}])

    assert "Too many unpaid orders" in answer["error"]
    assert len(store.orders) == MAX_UNPAID_ORDERS


# pay


@pytest.fixture
def kasuns_order(client, make_token) -> dict:
    return order(client, make_token, [{"name": INHALER, "quantity": 1}])


def test_an_approved_payment_pays_the_order_once(client, make_token, store, api, kasuns_order):
    token = payment_token(make_token, kasuns_order)

    paid = pay(client, token, kasuns_order["id"], 1450)

    assert paid["order_id"] == kasuns_order["id"]
    assert paid["amount_lkr"] == 1450
    assert paid["patient"] == KASUN
    assert paid["paid_by"] == AGENT
    assert paid["paid_at"] == NOW.isoformat()
    assert store.orders[0]["status"] == "paid"
    assert len(api.introspected) == 1
    assert api.reports == []


def test_an_approval_for_one_order_cannot_pay_another(client, make_token, store, api, kasuns_order):
    # Kasun approved "Pay LKR 1,450 to medibot-pharmacy" for his first order. The same approval must not pay a
    # second order, even one with the same amount and payee: the phone named the order.
    token = payment_token(make_token, kasuns_order)
    second = order(client, make_token, [{"name": INHALER, "quantity": 1}])

    refused = pay(client, token, second["id"], 1450)

    assert "different payment" in refused["error"]
    assert store.payments == []
    assert api.introspected == []  # refused before AgentPass was asked: the approval is not spent
    assert api.reports[-1]["reason"] == "approval_mismatch"
    # It still pays the order it was approved for.
    assert pay(client, token, kasuns_order["id"], 1450, request_id=2)["amount_lkr"] == 1450


def test_a_used_approval_is_refused_even_for_a_matching_order(client, make_token, store, api, kasuns_order):
    token = payment_token(make_token, kasuns_order)
    pay(client, token, kasuns_order["id"], 1450)
    second = order(client, make_token, [{"name": INHALER, "quantity": 1}])
    # The same approval (same jti), now naming the second order: AgentPass has seen it used once already.
    jti = jwt.decode(token, options={"verify_signature": False})["jti"]
    replayed = payment_token(make_token, second, jti=jti)

    again = pay(client, replayed, second["id"], 1450, request_id=2)

    assert "no longer valid" in again["error"]
    assert store.orders[1]["status"] == "awaiting_payment"
    assert len(store.payments) == 1
    assert api.reports[-1]["reason"] == "token_inactive"
    assert api.reports[-1]["tool"] == "pay"


@pytest.mark.parametrize(
    "details",
    [
        lambda order: None,
        lambda order: approved(order, amount=order["total_lkr"] * 10),
        lambda order: approved(order, amount=float(order["total_lkr"])),
        lambda order: approved(order, amount=True),
        lambda order: approved(order, payee="attacker-shop"),
        lambda order: approved(order, currency="USD"),
        lambda order: approved(order, type="refund"),
        lambda order: approved(order) + approved(order),
        lambda order: approved(order)[0],
    ],
    ids=["none", "ten times", "float", "bool", "payee", "currency", "type", "two payments", "not a list"],
)
def test_the_approval_must_name_exactly_this_payment(client, make_token, store, api, kasuns_order, details):
    token = payment_token(make_token, kasuns_order, authorization_details=details(kasuns_order))

    refused = pay(client, token, kasuns_order["id"], 1450)

    assert "error" in refused
    assert store.payments == []
    assert api.introspected == []
    assert api.reports[-1]["reason"] in ("approval_mismatch", "approval_without_details")


def test_agentpass_naming_another_payment_than_the_token_pays_nothing(
    client, make_token, store, api, kasuns_order
):
    # AgentPass is the truth: if its answer disagrees with the token's claim, nothing is paid.
    api.answer = _changed(authorization_details=approved(kasuns_order, amount=99))

    refused = pay(client, payment_token(make_token, kasuns_order), kasuns_order["id"], 1450)

    assert "different payment" in refused["error"]
    assert store.payments == []
    assert api.reports[-1]["reason"] == "approval_mismatch"


@pytest.mark.parametrize(
    "amount, payee, reason",
    [
        (1, PAYEE, "amount_mismatch"),
        (1450, "attacker-shop", "payee_mismatch"),
        (14500, PAYEE, "amount_mismatch"),
    ],
)
def test_a_wrong_amount_or_payee_is_refused_without_using_up_the_approval(
    client, make_token, store, api, kasuns_order, amount, payee, reason
):
    token = payment_token(make_token, kasuns_order)

    refused = pay(client, token, kasuns_order["id"], amount, payee)

    assert "must be the order's" in refused["error"]
    assert api.introspected == []  # the approval was not spent
    assert api.reports[0]["reason"] == reason
    # The same approval still pays the right amount to the right payee.
    assert pay(client, token, kasuns_order["id"], 1450, request_id=2)["amount_lkr"] == 1450


@pytest.mark.parametrize("amount", [1450.0, "1450", True, 0, -1450])
def test_the_amount_must_be_a_whole_number_of_rupees(client, make_token, store, kasuns_order, amount):
    refused = pay(client, payment_token(make_token, kasuns_order), kasuns_order["id"], amount)

    assert "amount" in refused["error"]
    assert store.payments == []


def test_someone_elses_order_looks_like_no_order(client, make_token, store, api):
    nimals = order(client, make_token, [{"name": INHALER, "quantity": 1}], sub=NIMAL)

    refused = pay(client, payment_token(make_token, nimals), nimals["id"], 1450)
    missing = pay(client, payment_token(make_token, nimals), "ord-" + "0" * 32, 1450, request_id=2)

    assert "No such order" in refused["error"]
    assert "No such order" in missing["error"]
    assert store.payments == []
    assert api.introspected == []
    assert [report["reason"] for report in api.reports] == ["not_own_order"]


def test_an_order_cannot_be_paid_twice(client, make_token, store, api, kasuns_order):
    pay(client, payment_token(make_token, kasuns_order), kasuns_order["id"], 1450)

    again = pay(client, payment_token(make_token, kasuns_order), kasuns_order["id"], 1450, request_id=2)

    assert "already paid" in again["error"]
    assert len(api.introspected) == 1
    assert len(store.payments) == 1


def test_a_token_that_is_not_single_use_cannot_pay(client, make_token, store, api, kasuns_order):
    refused = pay(client, make_token(scope="payments:write"), kasuns_order["id"], 1450)

    assert "one-time approval" in refused["error"]
    assert api.introspected == []
    assert store.payments == []


def test_without_an_answer_from_agentpass_nothing_is_paid(client, make_token, store, api, kasuns_order):
    api.down = True

    refused = pay(client, payment_token(make_token, kasuns_order), kasuns_order["id"], 1450)

    assert "nothing was paid" in refused["error"]
    assert store.orders[0]["status"] == "awaiting_payment"


def _changed(**changes):
    """An introspection answer that is genuine except for the given fields (None removes one)."""

    def answer(claims: dict) -> dict:
        result = {"active": True, "token_type": "Bearer", **claims}
        for name, value in changes.items():
            if value is None:
                result.pop(name, None)
            else:
                result[name] = value
        return result

    return answer


@pytest.mark.parametrize(
    "answer, reason",
    [
        (_changed(active=False), "token_inactive"),
        (_changed(active="true"), "token_inactive"),
        (_changed(single_use=None), "not_single_use"),
        (_changed(sub=NIMAL), "introspection_mismatch"),
        (_changed(jti="another-token"), "introspection_mismatch"),
        (_changed(client_id="another-agent"), "introspection_mismatch"),
        (_changed(iss="https://evil.example"), "introspection_mismatch"),
        (_changed(aud="https://records.example.test"), "introspection_mismatch"),
        (_changed(scope="medicine:order"), "introspection_mismatch"),
        (_changed(act={"sub": "another-agent"}), "introspection_mismatch"),
    ],
)
def test_an_answer_that_is_not_exactly_about_this_token_pays_nothing(
    client, make_token, store, api, kasuns_order, answer, reason
):
    api.answer = answer

    refused = pay(client, payment_token(make_token, kasuns_order), kasuns_order["id"], 1450)

    assert "error" in refused
    assert store.payments == []
    assert api.reports[-1]["reason"] == reason


def test_two_payments_of_one_order_at_the_same_moment_pay_once(store):
    placed = store.order([(INHALER, 1)], patient=KASUN, ordered_by=AGENT, now=NOW)
    results: list[str] = []

    def pay_it(approval: str) -> None:
        try:
            store.mark_paid(placed["id"], KASUN, 1450, PAYEE, paid_by=AGENT, approval=approval, now=NOW)
            results.append("paid")
        except OrderError:
            results.append("refused")

    threads = [threading.Thread(target=pay_it, args=(f"jti-{n}",)) for n in range(20)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()

    assert results.count("paid") == 1
    assert len(store.payments) == 1


# Idempotency-Key: a client that got no answer may ask again without ordering twice

KEY = "k" * 32


def order_with_key(client, token, key, items):
    headers = {"Accept": "application/json, text/event-stream", "Authorization": f"Bearer {token}"}
    if key is not None:
        headers["Idempotency-Key"] = key
    body = {
        "jsonrpc": "2.0",
        "id": 1,
        "method": "tools/call",
        "params": {"name": "order_medicine", "arguments": {"items": items}},
    }
    return client.post("/mcp", json=body, headers=headers)


def test_the_same_key_never_orders_twice(client, make_token, store):
    token, items = make_token(scope="medicine:order"), [{"name": INHALER, "quantity": 1}]

    first = result_of(order_with_key(client, token, KEY, items))
    again = result_of(order_with_key(client, token, KEY, items))

    assert again == first
    assert len(store.orders) == 1


def test_without_a_key_or_with_another_key_it_is_a_new_order(client, make_token, store):
    token, items = make_token(scope="medicine:order"), [{"name": INHALER, "quantity": 1}]
    for key in (None, None, KEY, "other-" + KEY):
        assert "error" not in result_of(order_with_key(client, token, key, items))
    assert len(store.orders) == 4


def test_a_key_belongs_to_one_person_and_one_order(client, make_token, store):
    items = [{"name": INHALER, "quantity": 1}]
    kasun, nimal = make_token(scope="medicine:order"), make_token(scope="medicine:order", sub=NIMAL)
    order_with_key(client, kasun, KEY, items)

    assert result_of(order_with_key(client, nimal, KEY, items))["patient"] == NIMAL
    different = result_of(order_with_key(client, kasun, KEY, [{"name": INHALER, "quantity": 2}]))
    assert "already used for a different order" in different["error"]
    assert len(store.orders) == 2


@pytest.mark.parametrize("key", ["short", "has spaces in it, sorry", "x" * 129])
def test_a_malformed_key_is_refused_before_any_tool(client, make_token, store, key):
    response = order_with_key(
        client, make_token(scope="medicine:order"), key, [{"name": INHALER, "quantity": 1}]
    )
    assert response.status_code == 400
    assert store.orders == []


def test_parallel_requests_with_one_key_place_one_order(store):
    placed: list[str] = []

    def place() -> None:
        placed.append(store.order([(INHALER, 1)], KASUN, AGENT, NOW, repeat_key=KEY)["id"])

    threads = [threading.Thread(target=place) for _ in range(8)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    assert len(placed) == 8 and len(set(placed)) == 1
    assert len(store.orders) == 1
