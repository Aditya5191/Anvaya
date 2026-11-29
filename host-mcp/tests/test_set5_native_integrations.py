"""Tests for Set 5: Native Android integrations tools."""

from __future__ import annotations

import json
import pytest


async def _call_tool(mcp, name: str, arguments: dict | None = None) -> dict:
    raw = await mcp.call_tool(name, arguments or {})
    if isinstance(raw, tuple) and len(raw) == 2 and isinstance(raw[1], dict):
        return raw[1]
    contents = raw[0] if isinstance(raw, tuple) else raw
    if isinstance(contents, list) and contents:
        text = getattr(contents[0], "text", None)
        if text:
            return json.loads(text)
    raise AssertionError(f"Unexpected MCP call_tool return shape for {name}: {raw!r}")


@pytest.mark.anyio
async def test_contacts_dial_and_prepare_sms(mock_runtime):
    mcp, _ = mock_runtime
    contacts = await _call_tool(mcp, "search_contacts", {"query": "Jemshetty"})
    assert contacts["ok"] is True
    assert contacts["count"] == 1
    assert contacts["contacts"][0]["display_name"] == "Aditya RJ"

    dial = await _call_tool(mcp, "dial_contact", {"contact_name": "Aditya RJ"})
    assert dial["ok"] is True
    assert dial["details"]["phone_number"] == "+919876543210"

    sms = await _call_tool(
        mcp,
        "prepare_sms",
        {"contact_name": "Alice", "body": "On my way!"},
    )
    assert sms["ok"] is True
    assert sms["details"]["recipient"] == "+919811112222"
    assert sms["details"]["body"] == "On my way!"


@pytest.mark.anyio
async def test_read_and_reply_notifications(mock_runtime):
    mcp, runtime = mock_runtime
    read_res = await _call_tool(mcp, "read_notifications", {})
    assert read_res["ok"] is True
    assert read_res["count"] == 2
    msg_notif = read_res["notifications"][0]
    assert msg_notif["has_reply_action"] is True

    # Silent reply blocked by default
    blocked = await _call_tool(
        mcp,
        "reply_to_notification",
        {"notification_key": msg_notif["key"], "reply_text": "See you!"},
    )
    assert blocked["ok"] is False
    assert blocked["error_code"] == "policy_denied"

    # Allowed when explicitly enabled
    runtime.policy.allow_silent_mutations = True
    reply_ok = await _call_tool(
        mcp,
        "reply_to_notification",
        {"notification_key": msg_notif["key"], "reply_text": "See you!"},
    )
    assert reply_ok["ok"] is True

    cal_notif = read_res["notifications"][1]
    reply_no_ri = await _call_tool(
        mcp,
        "reply_to_notification",
        {"notification_key": cal_notif["key"], "reply_text": "ok"},
    )
    assert reply_no_ri["ok"] is False


@pytest.mark.anyio
async def test_calendar_query_prepare_and_create(mock_runtime):
    mcp, runtime = mock_runtime
    initial = await _call_tool(mcp, "query_calendar", {})
    assert initial["ok"] is True
    assert initial["count"] == 1

    prep = await _call_tool(
        mcp,
        "create_calendar_event",
        {
            "title": "Design Review",
            "start_iso": "2026-12-01T14:00:00Z",
            "end_iso": "2026-12-01T15:00:00Z",
            "mode": "prepare",
        },
    )
    assert prep["ok"] is True
    assert prep["details"]["mode"] == "prepare"

    # Silent mode="create" blocked by default
    blocked_create = await _call_tool(
        mcp,
        "create_calendar_event",
        {
            "title": "Standup",
            "start_iso": "2026-12-02T09:00:00Z",
            "end_iso": "2026-12-02T09:15:00Z",
            "mode": "create",
        },
    )
    assert blocked_create["ok"] is False
    assert blocked_create["error_code"] == "policy_denied"

    # Allowed when explicitly enabled
    runtime.policy.allow_silent_mutations = True
    created = await _call_tool(
        mcp,
        "create_calendar_event",
        {
            "title": "Standup",
            "start_iso": "2026-12-02T09:00:00Z",
            "end_iso": "2026-12-02T09:15:00Z",
            "mode": "create",
        },
    )
    assert created["ok"] is True
    assert created["details"]["mode"] == "create"

    after = await _call_tool(mcp, "query_calendar", {"query": "Standup"})
    assert after["count"] == 1


@pytest.mark.anyio
async def test_documents_pick_share_and_open_uri_policy(mock_runtime):
    mcp, _ = mock_runtime
    picked = await _call_tool(mcp, "pick_document", {"mime_types": ["application/pdf"]})
    assert picked["ok"] is True
    uri = picked["documents"][0]["uri"]

    shared = await _call_tool(
        mcp,
        "share_document",
        {"uri": uri, "mime_type": "application/pdf", "text": "Here is the PDF"},
    )
    assert shared["ok"] is True

    opened = await _call_tool(mcp, "open_uri", {"uri": uri})
    assert opened["ok"] is True

    # Raw file:// URI must be denied by policy
    denied_share = await _call_tool(
        mcp, "share_document", {"uri": "file:///data/local/tmp/secret.txt"}
    )
    assert denied_share["ok"] is False
    assert denied_share["error_code"] == "policy_denied"

    denied_open = await _call_tool(mcp, "open_uri", {"uri": "file:///etc/hosts"})
    assert denied_open["ok"] is False
    assert denied_open["error_code"] == "policy_denied"
