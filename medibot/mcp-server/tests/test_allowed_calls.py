"""AgentPass is asked, and has written its audit row, before a tool acts; and only for a call that is fine."""

from __future__ import annotations

import pytest
from conftest import KASUN, call, result_of
from test_orders_and_payments import INHALER, order, pay, payment_token

BOOKING = {"doctor_id": "dr-perera", "date_time": "2026-12-21T09:00"}


def test_each_allowed_call_is_asked_about_by_its_name(client, make_token, api):
    call(client, make_token(), "search_doctors", {})
    call(client, make_token(), "book_appointment", BOOKING)
    placed = order(client, make_token, [{"name": INHALER, "quantity": 1}])
    pay(client, payment_token(make_token, placed), placed["id"], placed["total_lkr"])
    call(client, make_token(scope="records:read"), "get_patient_record", {"patient_id": KASUN})

    assert api.allowed == [
        "search_doctors",
        "book_appointment",
        "order_medicine",
        "pay",
        "get_patient_record",
    ]
    # What is done travels only where an approval must name it: never the medicine or the record.
    payment = {"type": "payment", "order_id": placed["id"], "amount": 1450, "currency": "LKR"}
    assert dict(api.asked)["pay"] == payment | {"payee": placed["payee"]}
    assert dict(api.asked)["order_medicine"] is None
    assert dict(api.asked)["get_patient_record"] is None


def test_nothing_is_done_before_agentpass_said_yes(client, make_token, store, api, monkeypatch):
    placed = order(client, make_token, [{"name": INHALER, "quantity": 1}])
    done_when_asked = []
    real = api.authorize_tool

    async def watching(token, tool, operation=None):
        done_when_asked.append((len(store.appointments), len(store.orders), len(store.payments)))
        return await real(token, tool, operation)

    monkeypatch.setattr(api, "authorize_tool", watching)
    call(client, make_token(), "book_appointment", BOOKING)
    order(client, make_token, [{"name": INHALER, "quantity": 1}])
    pay(client, payment_token(make_token, placed), placed["id"], placed["total_lkr"])

    assert done_when_asked == [(0, 1, 0), (1, 1, 0), (1, 2, 0)]
    assert (len(store.appointments), len(store.orders), len(store.payments)) == (1, 2, 1)


@pytest.mark.parametrize(
    ("scope", "tool", "arguments"),
    [
        ("doctors:read", "book_appointment", BOOKING),
        ("doctors:read", "search_doctors", {"date": "tomorrow"}),
        ("appointments:book", "book_appointment", BOOKING | {"doctor_id": "dr-nobody"}),
        ("appointments:book", "book_appointment", BOOKING | {"date_time": "2026-12-21T09:15"}),
        ("medicine:order", "order_medicine", {"items": [{"name": "morphine", "quantity": 1}]}),
        ("records:read", "get_patient_record", {"patient_id": "someone-else"}),
    ],
)
def test_a_call_that_cannot_work_never_reaches_agentpass(client, make_token, api, scope, tool, arguments):
    # AgentPass's yes uses an approval up, so a typo must be found before it is asked.
    call(client, make_token(scope=scope), tool, arguments)

    assert api.asked == []


def test_a_payment_that_cannot_work_never_reaches_agentpass(client, make_token, api):
    placed = order(client, make_token, [{"name": INHALER, "quantity": 1}])
    api.asked.clear()

    refused = pay(client, payment_token(make_token, placed), placed["id"], placed["total_lkr"] + 1)

    assert "error" in refused
    assert api.asked == []


def test_a_slot_taken_while_agentpass_was_asked_is_not_booked_twice(
    client, make_token, store, api, monkeypatch
):
    real = api.authorize_tool

    async def slow(token, tool, operation=None):
        # Someone else books the slot between the check and the yes.
        first = store.doctors[0]["id"]
        store.appointments.append({"doctor_id": first, "starts_at": "2026-12-21T09:00:00+05:30"})
        return await real(token, tool, operation)

    monkeypatch.setattr(api, "authorize_tool", slow)

    refused = result_of(call(client, make_token(), "book_appointment", BOOKING))

    assert "already taken" in refused["error"]
    assert len(store.appointments) == 1


def test_seconds_do_not_make_a_second_booking_of_one_slot(client, make_token, store):
    result_of(call(client, make_token(), "book_appointment", BOOKING))

    again = result_of(
        call(client, make_token(), "book_appointment", BOOKING | {"date_time": "2026-12-21T09:00:30"})
    )

    assert "error" in again
    assert len(store.appointments) == 1
