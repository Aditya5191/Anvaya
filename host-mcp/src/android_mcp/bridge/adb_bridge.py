"""Real Android Companion Bridge over `adb forward` + HTTP/WebSocket."""

from __future__ import annotations

import asyncio
import os
from pathlib import Path
import shutil
from typing import Any
import httpx

from android_mcp.bridge.base import BridgeError, DeviceBridge
from android_mcp.config import Settings
from android_mcp.models import (
    ActionDispatchResult,
    ActionObservationResult,
    AppInfo,
    AppMatch,
    CalendarEvent,
    ContactMatch,
    DeviceContext,
    ElementDetailsResult,
    FocusedElementResult,
    ForegroundAppInfo,
    GestureStroke,
    NotificationEventsBatch,
    PickDocumentResult,
    ShortcutRoute,
    TouchActionResult,
    UiActionInfo,
    UiDiffResult,
    UiEventsBatch,
    UiNode,
    UiTreeSnapshot,
    UserInterventionResult,
    VerifyUiConditionResult,
    WindowInfoResult,
)


class AdbCompanionBridge(DeviceBridge):
    """Communicates with the Kotlin Android Companion App bound to 127.0.0.1."""

    def __init__(
        self,
        settings: Settings,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.settings = settings
        headers: dict[str, str] = {}
        if settings.companion_token:
            headers["Authorization"] = f"Bearer {settings.companion_token}"
        self._client = httpx.AsyncClient(
            base_url=settings.base_url,
            headers=headers,
            timeout=httpx.Timeout(settings.request_timeout_s),
            transport=transport,
        )
        self._forwarded = False

    async def close(self) -> None:
        await self._client.aclose()

    @staticmethod
    def _find_adb_binary() -> str | None:
        on_path = shutil.which("adb")
        if on_path:
            return on_path
        candidates = []
        for env_var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
            root = os.environ.get(env_var)
            if root:
                candidates.append(Path(root) / "platform-tools" / "adb.exe")
                candidates.append(Path(root) / "platform-tools" / "adb")
        candidates.append(Path(r"C:\android-sdk\platform-tools\adb.exe"))
        for candidate in candidates:
            if candidate.is_file():
                return str(candidate)
        return None

    async def ensure_adb_forward(self) -> None:
        if self.settings.mode == "wifi" or not self.settings.auto_adb_forward or self._forwarded:
            return
        adb_bin = self._find_adb_binary()
        if not adb_bin:
            return
        port = str(self.settings.companion_port)
        proc = await asyncio.create_subprocess_exec(
            adb_bin,
            "forward",
            f"tcp:{port}",
            f"tcp:{port}",
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        _, stderr = await proc.communicate()
        if proc.returncode == 0:
            self._forwarded = True
        else:
            err = stderr.decode("utf-8", errors="replace").strip()
            raise BridgeError(
                f"adb forward tcp:{port} tcp:{port} failed: {err or 'no device connected'}"
            )

    async def _request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        json_body: dict[str, Any] | None = None,
        timeout_s: float | None = None,
    ) -> Any:
        await self.ensure_adb_forward()
        try:
            resp = await self._client.request(
                method,
                path,
                params=params,
                json=json_body,
                timeout=timeout_s if timeout_s is not None else self.settings.request_timeout_s,
            )
        except httpx.ConnectError as exc:
            self._forwarded = False
            if self.settings.mode == "wifi":
                raise BridgeError(
                    f"Cannot reach Android Companion over Wi-Fi at {self.settings.base_url}. "
                    "Ensure Wi-Fi Bridge Mode is enabled in Android MCP Companion, both devices are on the same Wi-Fi, "
                    "and ANDROID_MCP_HOST matches the phone IP shown in the app."
                ) from exc
            raise BridgeError(
                f"Cannot reach Android Companion at {self.settings.base_url}. "
                "Ensure USB debugging is enabled, the Android Companion App is running, "
                f"and `adb forward tcp:{self.settings.companion_port} tcp:{self.settings.companion_port}` is active."
            ) from exc
        except httpx.HTTPError as exc:
            raise BridgeError(f"HTTP request to Android Companion failed: {exc}") from exc

        if resp.status_code >= 400:
            try:
                detail = resp.json().get("error") or resp.text
            except Exception:
                detail = resp.text
            raise BridgeError(f"Companion error ({resp.status_code}) on {path}: {detail}")

        return resp.json()

    async def health(self) -> dict[str, Any]:
        return await self._request("GET", "/health")

    async def list_installed_apps(
        self,
        *,
        include_system: bool = False,
        launchable_only: bool = True,
        query: str | None = None,
    ) -> list[AppInfo]:
        data = await self._request(
            "GET",
            "/v1/apps",
            params={
                "include_system": str(include_system).lower(),
                "launchable_only": str(launchable_only).lower(),
                **({"query": query} if query else {}),
            },
        )
        return [AppInfo.model_validate(item) for item in data.get("apps", [])]

    async def resolve_app(self, alias_or_name: str, *, limit: int = 5) -> list[AppMatch]:
        data = await self._request(
            "POST",
            "/v1/apps/resolve",
            json_body={"query": alias_or_name, "limit": limit},
        )
        return [AppMatch.model_validate(item) for item in data.get("matches", [])]

    async def launch_app(
        self,
        *,
        package_name: str | None = None,
        alias_or_name: str | None = None,
        activity_name: str | None = None,
    ) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/apps/launch",
            json_body={
                "package_name": package_name,
                "alias_or_name": alias_or_name,
                "activity_name": activity_name,
            },
        )
        return ActionDispatchResult.model_validate(data)

    async def get_foreground_app(self) -> ForegroundAppInfo:
        data = await self._request("GET", "/v1/apps/foreground")
        return ForegroundAppInfo.model_validate(data)

    async def open_app_settings(self, package_name: str) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/apps/settings",
            json_body={"package_name": package_name},
        )
        return ActionDispatchResult.model_validate(data)

    async def launch_deep_link(
        self,
        *,
        uri: str,
        package_name: str | None = None,
        action: str | None = None,
    ) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/apps/deep-link",
            json_body={
                "uri": uri,
                "package_name": package_name,
                "action": action,
            },
        )
        return ActionDispatchResult.model_validate(data)

    # --- Set 2: UI understanding ---

    async def get_ui_tree(
        self,
        *,
        raw: bool = False,
        max_depth: int = 15,
        include_invisible: bool = False,
        window_id: int | None = None,
    ) -> UiTreeSnapshot:
        params: dict[str, Any] = {
            "raw": str(raw).lower(),
            "max_depth": max_depth,
            "include_invisible": str(include_invisible).lower(),
        }
        if window_id is not None:
            params["window_id"] = window_id
        data = await self._request("GET", "/v1/ui/tree", params=params)
        return UiTreeSnapshot.model_validate(data)

    async def find_elements(
        self,
        *,
        text: str | None = None,
        content_description: str | None = None,
        resource_id: str | None = None,
        class_name: str | None = None,
        clickable: bool | None = None,
        editable: bool | None = None,
        scrollable: bool | None = None,
        enabled: bool | None = None,
        checked: bool | None = None,
        exact: bool = False,
        snapshot_id: str | None = None,
        limit: int = 25,
    ) -> tuple[str, list[UiNode]]:
        data = await self._request(
            "POST",
            "/v1/ui/find",
            json_body={
                "text": text,
                "content_description": content_description,
                "resource_id": resource_id,
                "class_name": class_name,
                "clickable": clickable,
                "editable": editable,
                "scrollable": scrollable,
                "enabled": enabled,
                "checked": checked,
                "exact": exact,
                "snapshot_id": snapshot_id,
                "limit": limit,
            },
        )
        elements = [UiNode.model_validate(item) for item in data.get("elements", [])]
        return str(data["snapshot_id"]), elements

    async def get_element_details(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
    ) -> ElementDetailsResult:
        params = {"snapshot_id": snapshot_id} if snapshot_id else None
        data = await self._request("GET", f"/v1/ui/elements/{element_id}", params=params)
        return ElementDetailsResult.model_validate(data)

    async def get_focused_element(self) -> FocusedElementResult:
        data = await self._request("GET", "/v1/ui/focused")
        return FocusedElementResult.model_validate(data)

    async def get_window_info(self, *, include_all_windows: bool = False) -> WindowInfoResult:
        data = await self._request(
            "GET",
            "/v1/ui/windows",
            params={"include_all": str(include_all_windows).lower()},
        )
        return WindowInfoResult.model_validate(data)

    async def get_available_actions(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
    ) -> tuple[str, list[UiActionInfo]]:
        params = {"snapshot_id": snapshot_id} if snapshot_id else None
        data = await self._request(
            "GET", f"/v1/ui/elements/{element_id}/actions", params=params
        )
        actions = [UiActionInfo.model_validate(item) for item in data.get("actions", [])]
        return str(data["snapshot_id"]), actions

    async def get_ui_diff(
        self,
        *,
        from_snapshot_id: str | None = None,
        to_snapshot_id: str | None = None,
    ) -> UiDiffResult:
        data = await self._request(
            "POST",
            "/v1/ui/diff",
            json_body={
                "from_snapshot_id": from_snapshot_id,
                "to_snapshot_id": to_snapshot_id,
            },
        )
        return UiDiffResult.model_validate(data)

    # --- Set 3: Touch and navigation ---

    async def click_element(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
        fallback_to_ancestor: bool = True,
    ) -> TouchActionResult:
        data = await self._request(
            "POST",
            "/v1/touch/click",
            json_body={
                "element_id": element_id,
                "snapshot_id": snapshot_id,
                "fallback_to_ancestor": fallback_to_ancestor,
            },
        )
        return TouchActionResult.model_validate(data)

    async def long_click_element(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
        fallback_to_ancestor: bool = True,
    ) -> TouchActionResult:
        data = await self._request(
            "POST",
            "/v1/touch/long-click",
            json_body={
                "element_id": element_id,
                "snapshot_id": snapshot_id,
                "fallback_to_ancestor": fallback_to_ancestor,
            },
        )
        return TouchActionResult.model_validate(data)

    async def set_text(
        self,
        element_id: str,
        text: str,
        *,
        snapshot_id: str | None = None,
        clear_first: bool = True,
        submit: bool = False,
    ) -> TouchActionResult:
        data = await self._request(
            "POST",
            "/v1/touch/set-text",
            json_body={
                "element_id": element_id,
                "text": text,
                "snapshot_id": snapshot_id,
                "clear_first": clear_first,
                "submit": submit,
            },
        )
        return TouchActionResult.model_validate(data)

    async def scroll_element(
        self,
        *,
        element_id: str | None = None,
        direction: str = "down",
        snapshot_id: str | None = None,
    ) -> TouchActionResult:
        data = await self._request(
            "POST",
            "/v1/touch/scroll",
            json_body={
                "element_id": element_id,
                "direction": direction,
                "snapshot_id": snapshot_id,
            },
        )
        return TouchActionResult.model_validate(data)

    async def tap_coordinates(self, x: int, y: int) -> TouchActionResult:
        data = await self._request(
            "POST",
            "/v1/touch/tap",
            json_body={"x": x, "y": y},
        )
        return TouchActionResult.model_validate(data)

    async def swipe(
        self,
        start_x: int,
        start_y: int,
        end_x: int,
        end_y: int,
        duration_ms: int = 300,
    ) -> TouchActionResult:
        data = await self._request(
            "POST",
            "/v1/touch/swipe",
            json_body={
                "start_x": start_x,
                "start_y": start_y,
                "end_x": end_x,
                "end_y": end_y,
                "duration_ms": duration_ms,
            },
        )
        return TouchActionResult.model_validate(data)

    async def global_action(self, action: str) -> TouchActionResult:
        data = await self._request(
            "POST",
            "/v1/touch/global",
            json_body={"action": action},
        )
        return TouchActionResult.model_validate(data)

    # --- Set 4: Events and observation ---

    async def get_ui_events(
        self,
        *,
        since_seq: int = 0,
        event_types: list[str] | None = None,
        package_name: str | None = None,
        limit: int = 50,
    ) -> UiEventsBatch:
        params: dict[str, Any] = {"since_seq": since_seq, "limit": limit}
        if event_types:
            params["event_types"] = ",".join(event_types)
        if package_name:
            params["package_name"] = package_name
        data = await self._request("GET", "/v1/events/ui", params=params)
        return UiEventsBatch.model_validate(data)

    async def wait_for_ui_change(
        self,
        *,
        since_seq: int | None = None,
        event_types: list[str] | None = None,
        package_name: str | None = None,
        timeout_ms: int = 5000,
        settle_ms: int = 200,
    ) -> UiEventsBatch:
        params: dict[str, Any] = {
            "timeout_ms": timeout_ms,
            "settle_ms": settle_ms,
        }
        if since_seq is not None:
            params["since_seq"] = since_seq
        if event_types:
            params["event_types"] = ",".join(event_types)
        if package_name:
            params["package_name"] = package_name
        wait_timeout = max(self.settings.request_timeout_s, (timeout_ms + settle_ms) / 1000.0 + 5.0)
        data = await self._request("GET", "/v1/events/wait", params=params, timeout_s=wait_timeout)
        return UiEventsBatch.model_validate(data)

    async def get_notification_events(
        self,
        *,
        since_seq: int = 0,
        package_name: str | None = None,
        active_only: bool = True,
        limit: int = 30,
    ) -> NotificationEventsBatch:
        params: dict[str, Any] = {
            "since_seq": since_seq,
            "active_only": str(active_only).lower(),
            "limit": limit,
        }
        if package_name:
            params["package_name"] = package_name
        data = await self._request("GET", "/v1/events/notifications", params=params)
        return NotificationEventsBatch.model_validate(data)

    async def get_action_result(
        self,
        action_id: str | None = None,
        *,
        wait_settle_ms: int = 250,
    ) -> ActionObservationResult:
        path = (
            f"/v1/actions/{action_id}/result"
            if action_id
            else "/v1/actions/latest/result"
        )
        data = await self._request(
            "GET",
            path,
            params={"wait_settle_ms": wait_settle_ms},
            timeout_s=max(self.settings.request_timeout_s, wait_settle_ms / 1000.0 + 5.0),
        )
        return ActionObservationResult.model_validate(data)

    async def verify_ui_condition(
        self,
        *,
        expected_package: str | None = None,
        text: str | None = None,
        content_description: str | None = None,
        resource_id: str | None = None,
        state: str = "present",
        exact: bool = False,
    ) -> VerifyUiConditionResult:
        data = await self._request(
            "POST",
            "/v1/ui/verify",
            json_body={
                "expected_package": expected_package,
                "text": text,
                "content_description": content_description,
                "resource_id": resource_id,
                "state": state,
                "exact": exact,
            },
        )
        return VerifyUiConditionResult.model_validate(data)

    # --- Set 5: Native Android integrations ---

    async def search_contacts(self, query: str, *, limit: int = 10) -> list[ContactMatch]:
        data = await self._request(
            "GET",
            "/v1/native/contacts",
            params={"query": query, "limit": limit},
        )
        return [ContactMatch.model_validate(c) for c in data.get("contacts", [])]

    async def dial_contact(
        self,
        *,
        phone_number: str | None = None,
        contact_name: str | None = None,
    ) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/native/dial",
            json_body={"phone_number": phone_number, "contact_name": contact_name},
        )
        return ActionDispatchResult.model_validate(data)

    async def read_notifications(
        self,
        *,
        package_name: str | None = None,
        include_ongoing: bool = False,
        limit: int = 20,
    ) -> NotificationEventsBatch:
        params: dict[str, Any] = {
            "include_ongoing": str(include_ongoing).lower(),
            "limit": limit,
        }
        if package_name:
            params["package_name"] = package_name
        data = await self._request("GET", "/v1/native/notifications", params=params)
        return NotificationEventsBatch.model_validate(data)

    async def reply_to_notification(
        self,
        *,
        notification_key: str,
        reply_text: str,
    ) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/native/notifications/reply",
            json_body={"notification_key": notification_key, "reply_text": reply_text},
        )
        return ActionDispatchResult.model_validate(data)

    async def prepare_sms(
        self,
        *,
        recipient: str | None = None,
        contact_name: str | None = None,
        body: str = "",
    ) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/native/sms/prepare",
            json_body={
                "recipient": recipient,
                "contact_name": contact_name,
                "body": body,
            },
        )
        return ActionDispatchResult.model_validate(data)

    async def query_calendar(
        self,
        *,
        start_iso: str | None = None,
        end_iso: str | None = None,
        query: str | None = None,
        limit: int = 25,
    ) -> list[CalendarEvent]:
        params: dict[str, Any] = {"limit": limit}
        if start_iso:
            params["start_iso"] = start_iso
        if end_iso:
            params["end_iso"] = end_iso
        if query:
            params["query"] = query
        data = await self._request("GET", "/v1/native/calendar", params=params)
        return [CalendarEvent.model_validate(e) for e in data.get("events", [])]

    async def create_calendar_event(
        self,
        *,
        title: str,
        start_iso: str,
        end_iso: str,
        description: str | None = None,
        location: str | None = None,
        mode: str = "prepare",
        calendar_id: int | None = None,
    ) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/native/calendar/events",
            json_body={
                "title": title,
                "start_iso": start_iso,
                "end_iso": end_iso,
                "description": description,
                "location": location,
                "mode": mode,
                "calendar_id": calendar_id,
            },
        )
        return ActionDispatchResult.model_validate(data)

    async def pick_document(
        self,
        *,
        mime_types: list[str] | None = None,
        allow_multiple: bool = False,
        timeout_ms: int = 60000,
    ) -> PickDocumentResult:
        data = await self._request(
            "POST",
            "/v1/native/documents/pick",
            json_body={
                "mime_types": mime_types or ["*/*"],
                "allow_multiple": allow_multiple,
                "timeout_ms": timeout_ms,
            },
            timeout_s=max(self.settings.request_timeout_s, timeout_ms / 1000.0 + 5.0),
        )
        return PickDocumentResult.model_validate(data)

    async def share_document(
        self,
        *,
        uri: str,
        mime_type: str | None = None,
        target_package: str | None = None,
        text: str | None = None,
        title: str = "Share document",
    ) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/native/documents/share",
            json_body={
                "uri": uri,
                "mime_type": mime_type,
                "target_package": target_package,
                "text": text,
                "title": title,
            },
        )
        return ActionDispatchResult.model_validate(data)

    async def open_uri(
        self,
        *,
        uri: str,
        mime_type: str | None = None,
        package_name: str | None = None,
    ) -> ActionDispatchResult:
        data = await self._request(
            "POST",
            "/v1/native/uri/open",
            json_body={
                "uri": uri,
                "mime_type": mime_type,
                "package_name": package_name,
            },
        )
        return ActionDispatchResult.model_validate(data)

    async def perform_multi_step_gesture(
        self,
        strokes: list[GestureStroke],
    ) -> TouchActionResult:
        max_end_ms = max((s.start_time_ms + s.duration_ms for s in strokes), default=300)
        data = await self._request(
            "POST",
            "/v1/advanced/gesture",
            json_body={"strokes": [s.model_dump() for s in strokes]},
            timeout_s=max(self.settings.request_timeout_s, max_end_ms / 1000.0 + 10.0),
        )
        return TouchActionResult.model_validate(data)

    async def inspect_supported_shortcuts(
        self,
        *,
        package_name: str | None = None,
        query: str | None = None,
    ) -> list[ShortcutRoute]:
        params: dict[str, Any] = {}
        if package_name:
            params["package_name"] = package_name
        if query:
            params["query"] = query
        data = await self._request("GET", "/v1/advanced/shortcuts", params=params)
        return [ShortcutRoute.model_validate(item) for item in data.get("shortcuts", [])]

    async def get_device_context(self) -> DeviceContext:
        data = await self._request("GET", "/v1/advanced/context")
        return DeviceContext.model_validate(data)

    async def request_user_intervention(
        self,
        *,
        reason: str,
        instructions: str,
        timeout_ms: int = 120000,
        wait_for_completion: bool = True,
    ) -> UserInterventionResult:
        effective_timeout = (timeout_ms / 1000.0 + 15.0) if wait_for_completion else self.settings.request_timeout_s
        data = await self._request(
            "POST",
            "/v1/advanced/intervention",
            json_body={
                "reason": reason,
                "instructions": instructions,
                "timeout_ms": timeout_ms,
                "wait_for_completion": wait_for_completion,
            },
            timeout_s=max(self.settings.request_timeout_s, effective_timeout),
        )
        return UserInterventionResult.model_validate(data)
