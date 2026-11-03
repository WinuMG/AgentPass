import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from scopes import RESOURCE, TOOL_SCOPES, is_allowed, protected_resource_metadata  # noqa: E402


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


def test_scope_check():
    assert is_allowed("book_appointment", "doctors:read appointments:book")
    assert not is_allowed("pay", "appointments:book")
    assert not is_allowed("unknown_tool", "doctors:read")
