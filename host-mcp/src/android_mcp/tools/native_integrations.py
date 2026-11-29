"""Set 5: Native Android integrations MCP tools."""

from __future__ import annotations

from typing import Annotated, Any, Literal
from urllib.parse import urlparse
from mcp.server.fastmcp import FastMCP
from pydantic import Field

from android_mcp.tools.common import AppRuntime, error_response, handle_bridge_exception


def _check_cap(runtime: AppRuntime, capability: str, *, mutating: bool) -> dict[str, Any] | None:
    decision = runtime.policy.check_capability(capability, mutating=mutating)
    if not decision.allowed:
        return error_response(
            decision.reason,
            code="policy_denied",
            matched_rule=decision.matched_rule,
        )
    return None


def register_native_integrations_tools(mcp: FastMCP, runtime: AppRuntime) -> None:
    """Register Set 5 (Native Android integrations) tools on the FastMCP server."""

    @mcp.tool()
    async def search_contacts(query: str, limit: int = 10) -> dict[str, Any]:
        """Resolve names and confirmed aliases through ContactsContract."""
        req = {"query": query, "limit": limit}
        denied = _check_cap(runtime, "contacts", mutating=False)
        if denied:
            runtime.record(tool_name="search_contacts", request_payload=req, response_payload=denied, success=False)
            return denied
        if not query.strip():
            res = error_response("query must not be empty.", code="invalid_argument")
            runtime.record(tool_name="search_contacts", request_payload=req, response_payload=res, success=False)
            return res
        try:
            contacts = await runtime.bridge.search_contacts(query.strip(), limit=limit)
            res = {"ok": True, "count": len(contacts), "contacts": [c.model_dump() for c in contacts]}
            runtime.record(tool_name="search_contacts", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="search_contacts", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def dial_contact(
        phone_number: Annotated[str | None, Field(description="Explicit phone number to pre-fill in the visible Dialer screen.")] = None,
        contact_name: Annotated[str | None, Field(description="Contact name to resolve if phone_number is omitted.")] = None,
    ) -> dict[str, Any]:
        """Open the visible Android Dialer pre-populated with a number or contact (never places calls silently)."""
        req = {"phone_number": phone_number, "contact_name": contact_name}
        denied = _check_cap(runtime, "dialer", mutating=True)
        if denied:
            runtime.record(tool_name="dial_contact", request_payload=req, response_payload=denied, success=False)
            return denied
        if not (phone_number and phone_number.strip()) and not (contact_name and contact_name.strip()):
            res = error_response("Provide either phone_number or contact_name.", code="invalid_argument")
            runtime.record(tool_name="dial_contact", request_payload=req, response_payload=res, success=False)
            return res
        try:
            result = await runtime.bridge.dial_contact(
                phone_number=phone_number, contact_name=contact_name
            )
            res = result.model_dump()
            runtime.record(tool_name="dial_contact", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="dial_contact", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def read_notifications(
        package_name: str | None = None,
        include_ongoing: bool = False,
        limit: int = 20,
    ) -> dict[str, Any]:
        """Read permitted notification content."""
        req = {
            "package_name": package_name,
            "include_ongoing": include_ongoing,
            "limit": limit,
        }
        if package_name and package_name in runtime.policy.blocked_packages:
            res = error_response(
                f"Notifications for '{package_name}' are blocked by policy.",
                code="policy_denied",
                matched_rule="blocked_package",
            )
            runtime.record(tool_name="read_notifications", request_payload=req, response_payload=res, success=False)
            return res
        try:
            batch = await runtime.bridge.read_notifications(
                package_name=package_name,
                include_ongoing=include_ongoing,
                limit=limit,
            )
            safe_events = [
                ev.model_dump()
                for ev in batch.events
                if ev.package_name not in runtime.policy.blocked_packages
            ]
            res = {
                "ok": True,
                "listener_enabled": batch.listener_enabled,
                "count": len(safe_events),
                "notifications": safe_events,
            }
            runtime.record(tool_name="read_notifications", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="read_notifications", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def reply_to_notification(
        notification_key: Annotated[str, Field(description="Notification key returned by read_notifications().")],
        reply_text: Annotated[str, Field(description="Reply message text.")],
    ) -> dict[str, Any]:
        """Send an inline RemoteInput notification reply. Denied by default (no_silent_mutations) unless ANDROID_MCP_ALLOW_SILENT_MUTATIONS=true; prefer opening the app UI visibly."""
        req = {"notification_key": notification_key, "reply_text": reply_text}
        if not runtime.policy.allow_silent_mutations:
            res = error_response(
                "Silent background notification reply is disabled; open the app and reply visibly on screen.",
                code="policy_denied",
                matched_rule="no_silent_mutations",
            )
            runtime.record(tool_name="reply_to_notification", request_payload=req, response_payload=res, success=False)
            return res
        denied = _check_cap(runtime, "notification_reply", mutating=True)
        if denied:
            runtime.record(tool_name="reply_to_notification", request_payload=req, response_payload=denied, success=False)
            return denied
        if not notification_key.strip() or not reply_text:
            res = error_response(
                "Both notification_key and non-empty reply_text are required.",
                code="invalid_argument",
            )
            runtime.record(tool_name="reply_to_notification", request_payload=req, response_payload=res, success=False)
            return res
        try:
            result = await runtime.bridge.reply_to_notification(
                notification_key=notification_key.strip(),
                reply_text=reply_text,
            )
            res = result.model_dump()
            runtime.record(tool_name="reply_to_notification", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="reply_to_notification", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def prepare_sms(
        recipient: Annotated[str | None, Field(description="Destination phone number.")] = None,
        contact_name: Annotated[str | None, Field(description="Contact display name if recipient number is omitted.")] = None,
        body: Annotated[str, Field(description="Prefilled SMS message text for the visible compose UI.")] = "",
    ) -> dict[str, Any]:
        """Open the default SMS app composer screen pre-filled for visible user review (never sends silently)."""
        req = {"recipient": recipient, "contact_name": contact_name, "body": body}
        denied = _check_cap(runtime, "sms_draft", mutating=True)
        if denied:
            runtime.record(tool_name="prepare_sms", request_payload=req, response_payload=denied, success=False)
            return denied
        if not (recipient and recipient.strip()) and not (contact_name and contact_name.strip()):
            res = error_response("Provide either recipient or contact_name.", code="invalid_argument")
            runtime.record(tool_name="prepare_sms", request_payload=req, response_payload=res, success=False)
            return res
        try:
            result = await runtime.bridge.prepare_sms(
                recipient=recipient, contact_name=contact_name, body=body
            )
            res = result.model_dump()
            runtime.record(tool_name="prepare_sms", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="prepare_sms", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def query_calendar(
        start_iso: str | None = None,
        end_iso: str | None = None,
        query: str | None = None,
        limit: int = 25,
    ) -> dict[str, Any]:
        """Read permitted calendar events."""
        req = {
            "start_iso": start_iso,
            "end_iso": end_iso,
            "query": query,
            "limit": limit,
        }
        denied = _check_cap(runtime, "calendar_read", mutating=False)
        if denied:
            runtime.record(tool_name="query_calendar", request_payload=req, response_payload=denied, success=False)
            return denied
        try:
            events = await runtime.bridge.query_calendar(
                start_iso=start_iso, end_iso=end_iso, query=query, limit=limit
            )
            res = {"ok": True, "count": len(events), "events": [e.model_dump() for e in events]}
            runtime.record(tool_name="query_calendar", request_payload=req, response_payload=res, success=True)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="query_calendar", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def create_calendar_event(
        title: Annotated[str, Field(description="Event title/summary.")],
        start_iso: Annotated[str, Field(description="Start timestamp in ISO-8601 format, e.g. '2026-12-21T10:00:00+05:30'.")],
        end_iso: Annotated[str, Field(description="End timestamp in ISO-8601 format, e.g. '2026-12-21T11:00:00+05:30'.")],
        description: Annotated[str | None, Field(description="Optional event notes/description.")] = None,
        location: Annotated[str | None, Field(description="Optional event location.")] = None,
        mode: Annotated[Literal["prepare", "create"], Field(description="'prepare' (default) opens the visible Calendar insert screen so the user sees it; 'create' attempts background insertion and is denied unless ANDROID_MCP_ALLOW_SILENT_MUTATIONS=true.")] = "prepare",
        calendar_id: Annotated[int | None, Field(description="Target calendar ID (only used in 'create' mode).")] = None,
    ) -> dict[str, Any]:
        """Open the visible Calendar event editor ('prepare') or create a calendar event when explicitly permitted."""
        req = {
            "title": title,
            "start_iso": start_iso,
            "end_iso": end_iso,
            "description": description,
            "location": location,
            "mode": mode,
            "calendar_id": calendar_id,
        }
        denied = _check_cap(runtime, "calendar_write", mutating=True)
        if denied:
            runtime.record(tool_name="create_calendar_event", request_payload=req, response_payload=denied, success=False)
            return denied
        if mode == "create" and not runtime.policy.allow_silent_mutations:
            res = error_response(
                "Silent background calendar insertion ('mode=create') is disabled; use mode='prepare' so the Calendar UI opens on screen.",
                code="policy_denied",
                matched_rule="no_silent_mutations",
            )
            runtime.record(tool_name="create_calendar_event", request_payload=req, response_payload=res, success=False)
            return res
        if not title.strip():
            res = error_response("Event title must not be empty.", code="invalid_argument")
            runtime.record(tool_name="create_calendar_event", request_payload=req, response_payload=res, success=False)
            return res
        try:
            result = await runtime.bridge.create_calendar_event(
                title=title.strip(),
                start_iso=start_iso,
                end_iso=end_iso,
                description=description,
                location=location,
                mode=mode,
                calendar_id=calendar_id,
            )
            res = result.model_dump()
            runtime.record(tool_name="create_calendar_event", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="create_calendar_event", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def pick_document(
        mime_types: list[str] | None = None,
        allow_multiple: bool = False,
        timeout_ms: int = 60000,
    ) -> dict[str, Any]:
        """Use the Storage Access Framework to select a document."""
        req = {
            "mime_types": mime_types,
            "allow_multiple": allow_multiple,
            "timeout_ms": timeout_ms,
        }
        denied = _check_cap(runtime, "documents", mutating=True)
        if denied:
            runtime.record(tool_name="pick_document", request_payload=req, response_payload=denied, success=False)
            return denied
        try:
            picked = await runtime.bridge.pick_document(
                mime_types=mime_types,
                allow_multiple=allow_multiple,
                timeout_ms=timeout_ms,
            )
            res = picked.model_dump()
            runtime.record(tool_name="pick_document", request_payload=req, response_payload=res, success=picked.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="pick_document", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def share_document(
        uri: str,
        mime_type: str | None = None,
        target_package: str | None = None,
        text: str | None = None,
        title: str = "Share document",
    ) -> dict[str, Any]:
        """Share an authorized document URI through an Android intent."""
        req = {
            "uri": uri,
            "mime_type": mime_type,
            "target_package": target_package,
            "text": text,
            "title": title,
        }
        if target_package:
            pkg_dec = runtime.policy.check_package(target_package, capability="documents")
            if not pkg_dec.allowed:
                res = error_response(pkg_dec.reason, code="policy_denied", matched_rule=pkg_dec.matched_rule)
                runtime.record(tool_name="share_document", request_payload=req, response_payload=res, success=False)
                return res
        else:
            denied = _check_cap(runtime, "documents", mutating=True)
            if denied:
                runtime.record(tool_name="share_document", request_payload=req, response_payload=denied, success=False)
                return denied

        scheme = urlparse(uri.strip()).scheme.lower()
        if scheme != "content":
            res = error_response(
                f"share_document only permits authorized content:// URIs (got '{scheme}').",
                code="policy_denied",
                matched_rule="content_uri_required",
            )
            runtime.record(tool_name="share_document", request_payload=req, response_payload=res, success=False)
            return res

        try:
            result = await runtime.bridge.share_document(
                uri=uri.strip(),
                mime_type=mime_type,
                target_package=target_package,
                text=text,
                title=title,
            )
            res = result.model_dump()
            runtime.record(tool_name="share_document", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="share_document", request_payload=req, response_payload=res, success=False)
            return res

    @mcp.tool()
    async def open_uri(
        uri: str,
        mime_type: str | None = None,
        package_name: str | None = None,
    ) -> dict[str, Any]:
        """Open a validated content URI with appropriate grants."""
        req = {"uri": uri, "mime_type": mime_type, "package_name": package_name}
        scheme = urlparse(uri.strip()).scheme.lower()
        if scheme not in {"content", "https", "http"}:
            res = error_response(
                f"URI scheme '{scheme}' is not permitted in open_uri (allowed: content, https, http).",
                code="policy_denied",
                matched_rule="blocked_uri_scheme",
            )
            runtime.record(tool_name="open_uri", request_payload=req, response_payload=res, success=False)
            return res
        if package_name:
            pkg_dec = runtime.policy.check_package(package_name, capability="documents")
            if not pkg_dec.allowed:
                res = error_response(pkg_dec.reason, code="policy_denied", matched_rule=pkg_dec.matched_rule)
                runtime.record(tool_name="open_uri", request_payload=req, response_payload=res, success=False)
                return res
        else:
            denied = _check_cap(runtime, "documents", mutating=True)
            if denied:
                runtime.record(tool_name="open_uri", request_payload=req, response_payload=denied, success=False)
                return denied
        try:
            result = await runtime.bridge.open_uri(
                uri=uri.strip(),
                mime_type=mime_type,
                package_name=package_name,
            )
            res = result.model_dump()
            runtime.record(tool_name="open_uri", request_payload=req, response_payload=res, success=result.ok)
            return res
        except Exception as exc:
            res = handle_bridge_exception(exc)
            runtime.record(tool_name="open_uri", request_payload=req, response_payload=res, success=False)
            return res
