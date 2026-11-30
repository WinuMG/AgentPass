import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import pytest  # noqa: E402
from mcp.server.auth.provider import AccessToken  # noqa: E402

from policy import Denied, check_call  # noqa: E402
from scopes import RESOURCE, TOOL_SCOPES, protected_resource_metadata  # noqa: E402

KASUN = "7f1c2d3e-0000-4000-8000-000000000001"


def token(scopes: str, subject: str = KASUN) -> AccessToken:
    return AccessToken(token="t", client_id="agent-x", scopes=scopes.split(), subject=subject)


def test_every_tool_has_a_scope():
    assert set(TOOL_SCOPES) == {
        "search_doctors",
        "book_appointment",
        "order_medicine",
        "pay",
        "get_patient_record",
    }


def test_metadata_lists_all_scopes():
    meta = protected_resource_metadata()
    assert meta["resource"] == RESOURCE
    assert set(meta["scopes_supported"]) == set(TOOL_SCOPES.values())


def test_each_tool_needs_its_own_scope():
    check_call("book_appointment", {}, token("doctors:read appointments:book"))
    with pytest.raises(Denied) as denied:
        check_call("pay", {}, token("appointments:book"))
    assert (denied.value.reason, denied.value.scope) == ("insufficient_scope", "payments:write")
    check_call("unknown_tool", {}, token(""))  # the SDK answers that it does not exist


def test_person_tools_need_a_person():
    with pytest.raises(Denied, match="A person must be behind this token"):
        check_call("order_medicine", {}, token("medicine:order", subject="agent-x"))
    check_call("search_doctors", {}, token("doctors:read", subject="agent-x"))


def test_a_record_is_only_for_its_own_person():
    check_call("get_patient_record", {"patient_id": KASUN}, token("records:read"))
    with pytest.raises(Denied, match="You can only see your own record"):
        check_call("get_patient_record", {"patient_id": "someone-else"}, token("records:read"))
    # Not text: left to the SDK's argument check, and the tool checks again afterwards.
    check_call("get_patient_record", {"patient_id": 7}, token("records:read"))
