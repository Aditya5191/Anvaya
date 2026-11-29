"""Deterministic local MockDeviceBridge for testing without a physical phone."""

from __future__ import annotations

import asyncio
from collections import OrderedDict
from difflib import SequenceMatcher
from typing import Any
from urllib.parse import urlparse

from android_mcp.bridge.base import BridgeError, DeviceBridge
from android_mcp.models import (
    ActionDispatchResult,
    ActionObservationResult,
    AppInfo,
    AppMatch,
    BoundsRect,
    CalendarEvent,
    ContactMatch,
    DeviceContext,
    DocumentInfo,
    ElementDetailsResult,
    FocusedElementResult,
    ForegroundAppInfo,
    GestureStroke,
    NotificationEvent,
    NotificationEventsBatch,
    PickDocumentResult,
    ShortcutRoute,
    TouchActionResult,
    UiActionInfo,
    UiDiffChange,
    UiDiffResult,
    UiEvent,
    UiEventsBatch,
    UiNode,
    UiTreeSnapshot,
    UserInterventionResult,
    VerifyUiConditionResult,
    WindowInfoResult,
    WindowMetadata,
)


SPOKEN_ALIASES: dict[str, tuple[str, ...]] = {
    "messages": ("sms", "text", "messaging", "messages"),
    "phone": ("dialer", "call", "calls", "phone"),
    "camera": ("camera", "photos", "take photo"),
    "browser": ("chrome", "browser", "web", "internet"),
    "settings": ("settings", "system settings", "preferences"),
    "calendar": ("calendar", "schedule", "events"),
    "contacts": ("contacts", "people", "address book"),
    "clock": ("clock", "alarm", "timer"),
    "files": ("files", "file manager", "documents"),
    "whatsapp": ("whatsapp", "wa"),
    "youtube": ("youtube", "yt"),
}

ACTION_NAME_TO_ID: dict[str, tuple[int, str, list[str]]] = {
    "click": (16, "Click", []),
    "long_click": (32, "Long click", []),
    "focus": (1, "Focus", []),
    "clear_focus": (2, "Clear focus", []),
    "set_text": (2097152, "Set text", ["ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE"]),
    "scroll_forward": (4096, "Scroll forward", []),
    "scroll_backward": (8192, "Scroll backward", []),
    "copy": (16384, "Copy", []),
    "paste": (32768, "Paste", []),
}

LAYOUT_WRAPPER_CLASSES: frozenset[str] = frozenset(
    {
        "android.widget.FrameLayout",
        "android.widget.LinearLayout",
        "android.widget.RelativeLayout",
        "androidx.constraintlayout.widget.ConstraintLayout",
        "android.view.ViewGroup",
    }
)


class MockDeviceBridge(DeviceBridge):
    """Stateful in-memory Android simulator supporting Set 1 and Set 2."""

    def __init__(self) -> None:
        self._apps: list[AppInfo] = [
            AppInfo(
                package_name="com.google.android.apps.messaging",
                app_name="Messages",
                launchable=True,
                enabled=True,
                is_system=True,
                version_name="2026.10",
                main_activity="com.google.android.apps.messaging.ui.ConversationListActivity",
                categories=["sms", "communication"],
                aliases=["messages", "sms", "text", "messaging"],
            ),
            AppInfo(
                package_name="com.google.android.dialer",
                app_name="Phone",
                launchable=True,
                enabled=True,
                is_system=True,
                version_name="145.0",
                main_activity="com.google.android.dialer.extensions.GoogleDialtactsActivity",
                categories=["dialer", "communication"],
                aliases=["phone", "dialer", "call", "calls"],
            ),
            AppInfo(
                package_name="com.android.chrome",
                app_name="Chrome",
                launchable=True,
                enabled=True,
                is_system=True,
                version_name="131.0",
                main_activity="com.google.android.apps.chrome.Main",
                categories=["browser"],
                aliases=["chrome", "browser", "web", "internet"],
            ),
            AppInfo(
                package_name="com.android.settings",
                app_name="Settings",
                launchable=True,
                enabled=True,
                is_system=True,
                version_name="15",
                main_activity="com.android.settings.Settings",
                categories=["settings"],
                aliases=["settings", "preferences"],
            ),
            AppInfo(
                package_name="com.google.android.calendar",
                app_name="Calendar",
                launchable=True,
                enabled=True,
                is_system=False,
                version_name="2026.44",
                main_activity="com.android.calendar.AllInOneActivity",
                categories=["calendar"],
                aliases=["calendar", "schedule", "events"],
            ),
            AppInfo(
                package_name="com.google.android.contacts",
                app_name="Contacts",
                launchable=True,
                enabled=True,
                is_system=True,
                version_name="4.42",
                main_activity="com.android.contacts.activities.PeopleActivity",
                categories=["contacts"],
                aliases=["contacts", "people", "address book"],
            ),
            AppInfo(
                package_name="com.whatsapp",
                app_name="WhatsApp",
                launchable=True,
                enabled=True,
                is_system=False,
                version_name="2.26.20",
                main_activity="com.whatsapp.Main",
                categories=["messaging"],
                aliases=["whatsapp", "wa"],
            ),
            AppInfo(
                package_name="com.google.android.youtube",
                app_name="YouTube",
                launchable=True,
                enabled=True,
                is_system=False,
                version_name="20.10",
                main_activity="com.google.android.youtube.HomeActivity",
                categories=["video"],
                aliases=["youtube", "yt"],
            ),
            AppInfo(
                package_name="com.android.providers.telephony",
                app_name="Phone and Messaging Storage",
                launchable=False,
                enabled=True,
                is_system=True,
                version_name="15",
                main_activity=None,
                categories=["provider"],
                aliases=[],
            ),
            AppInfo(
                package_name="com.x8bit.bitwarden",
                app_name="Bitwarden",
                launchable=True,
                enabled=True,
                is_system=False,
                version_name="2026.8",
                main_activity="com.x8bit.bitwarden.MainActivity",
                categories=["password_manager"],
                aliases=["bitwarden", "passwords"],
            ),
        ]
        self._foreground = ForegroundAppInfo(
            package_name="com.google.android.apps.nexuslauncher",
            activity_name="com.google.android.nexuslauncher.NexusLauncherActivity",
            window_title="Home",
            source="mock",
        )
        self._last_deep_link: dict[str, Any] | None = None
        self._snapshot_seq = 0
        self._action_seq = 0
        self._ui_event_seq = 0
        self._notif_seq = 0
        self._snapshots: OrderedDict[str, UiTreeSnapshot] = OrderedDict()
        self._ui_events: list[UiEvent] = []
        self._action_records: dict[str, ActionObservationResult] = {}
        self._notifications: list[NotificationEvent] = [
            NotificationEvent(
                seq=1,
                key="0|com.google.android.apps.messaging|101|null|10001",
                package_name="com.google.android.apps.messaging",
                app_name="Messages",
                title="Alice",
                text="See you at 6pm!",
                status="posted",
                has_reply_action=True,
                actions=["Reply", "Mark as read"],
            ),
            NotificationEvent(
                seq=2,
                key="0|com.google.android.calendar|202|null|10002",
                package_name="com.google.android.calendar",
                app_name="Calendar",
                title="Standup Meeting",
                text="Starts in 10 minutes",
                status="posted",
                has_reply_action=False,
                actions=["Snooze"],
            ),
        ]
        self._notif_seq = 2
        self._nav_stack: list[ForegroundAppInfo] = []
        self._screen_texts: dict[str, str] = {
            "search_box": "",
            "message_input": "",
            "wifi_enabled": "ON",
            "password_field": "supersecret123",
        }
        self._display_width = 1080
        self._display_height = 2400
        self._last_system_panel: str | None = None
        self._scroll_offset = 0
        self._contacts: list[ContactMatch] = [
            ContactMatch(
                contact_id="c1",
                display_name="Aditya RJ",
                nickname="Jemshetty",
                phone_numbers=["+919876543210"],
                emails=["aditya.jemshetty@gmail.com"],
            ),
            ContactMatch(
                contact_id="c2",
                display_name="Alice",
                nickname="Ali",
                phone_numbers=["+919811112222"],
                emails=["alice@example.com"],
            ),
        ]
        self._calendar_events: list[CalendarEvent] = [
            CalendarEvent(
                event_id=101,
                calendar_id=1,
                title="Project Sync",
                description="Review Android MCP milestones",
                location="Google Meet",
                start_iso="2026-11-30T10:00:00Z",
                end_iso="2026-11-30T10:30:00Z",
            )
        ]
        self._next_event_id = 102
        self._notification_replies: list[dict[str, str]] = []
        self._authorized_docs: list[DocumentInfo] = [
            DocumentInfo(
                uri="content://com.android.providers.downloads.documents/document/42",
                display_name="architecture.pdf",
                mime_type="application/pdf",
                size_bytes=204800,
            )
        ]

    def _emit_ui_event(
        self,
        event_type: str,
        *,
        package_name: str | None = None,
        class_name: str | None = None,
        text: str | None = None,
    ) -> UiEvent:
        self._ui_event_seq += 1
        ev = UiEvent(
            seq=self._ui_event_seq,
            event_type=event_type,
            package_name=package_name or self._foreground.package_name,
            class_name=class_name,
            text=text,
        )
        self._ui_events.append(ev)
        if len(self._ui_events) > 500:
            self._ui_events = self._ui_events[-500:]
        return ev

    def _record_touch_observation(
        self,
        res: TouchActionResult,
        *,
        pre_pkg: str | None,
        pre_seq: int,
        events: list[UiEvent],
    ) -> TouchActionResult:
        aid = res.action_id or self._next_action_id()
        res = res.model_copy(update={"action_id": aid})
        self._action_records[aid] = ActionObservationResult(
            ok=res.ok,
            action_id=aid,
            action=res.action,
            dispatched=res.dispatched,
            message=res.message,
            pre_package=pre_pkg,
            post_package=self._foreground.package_name,
            pre_seq=pre_seq,
            post_seq=self._ui_event_seq,
            ui_changed=bool(events) or (self._foreground.package_name != pre_pkg),
            observed_events=events,
        )
        return res

    # --- Set 1 ---

    async def health(self) -> dict[str, Any]:
        return {
            "status": "ok",
            "mode": "mock",
            "accessibility_enabled": True,
            "notification_listener_enabled": True,
            "sdk_int": 35,
        }

    async def list_installed_apps(
        self,
        *,
        include_system: bool = False,
        launchable_only: bool = True,
        query: str | None = None,
    ) -> list[AppInfo]:
        q = query.strip().lower() if query else None
        results: list[AppInfo] = []
        for app in self._apps:
            if not include_system and app.is_system and not app.launchable:
                continue
            if launchable_only and not app.launchable:
                continue
            if q:
                haystack = " ".join(
                    [app.app_name, app.package_name, *app.aliases, *app.categories]
                ).lower()
                if q not in haystack:
                    continue
            results.append(app)
        return results

    async def resolve_app(self, alias_or_name: str, *, limit: int = 5) -> list[AppMatch]:
        needle = alias_or_name.strip().lower()
        if not needle:
            return []

        expanded_terms = {needle}
        for canonical, words in SPOKEN_ALIASES.items():
            if needle == canonical or needle in words:
                expanded_terms.add(canonical)
                expanded_terms.update(words)

        scored: list[AppMatch] = []
        for app in self._apps:
            if not app.launchable or not app.enabled:
                continue
            label_l = app.app_name.lower()
            pkg_l = app.package_name.lower()
            alias_set = {a.lower() for a in app.aliases}

            if needle == pkg_l:
                scored.append(AppMatch(app=app, score=1.0, matched_by="exact_package"))
                continue
            if needle == label_l:
                scored.append(AppMatch(app=app, score=0.98, matched_by="exact_label"))
                continue
            if needle in alias_set or expanded_terms.intersection(alias_set):
                scored.append(AppMatch(app=app, score=0.93, matched_by="spoken_alias"))
                continue
            if needle in label_l or needle in pkg_l:
                scored.append(AppMatch(app=app, score=0.82, matched_by="substring"))
                continue

            ratio = SequenceMatcher(None, needle, label_l).ratio()
            if ratio >= 0.55:
                scored.append(AppMatch(app=app, score=round(ratio * 0.8, 3), matched_by="fuzzy_label"))

        scored.sort(key=lambda m: m.score, reverse=True)
        return scored[: max(1, limit)]

    async def launch_app(
        self,
        *,
        package_name: str | None = None,
        alias_or_name: str | None = None,
        activity_name: str | None = None,
    ) -> ActionDispatchResult:
        target_app: AppInfo | None = None
        if package_name:
            for app in self._apps:
                if app.package_name == package_name:
                    target_app = app
                    break
            if target_app is None:
                return ActionDispatchResult(
                    ok=False,
                    message=f"Package '{package_name}' is not installed.",
                    package_name=package_name,
                )
        elif alias_or_name:
            matches = await self.resolve_app(alias_or_name, limit=1)
            if not matches:
                return ActionDispatchResult(
                    ok=False,
                    message=f"Could not resolve app '{alias_or_name}'.",
                )
            target_app = matches[0].app
        else:
            return ActionDispatchResult(
                ok=False,
                message="Either package_name or alias_or_name must be provided.",
            )

        if not target_app.enabled or not target_app.launchable:
            return ActionDispatchResult(
                ok=False,
                message=f"App '{target_app.package_name}' is not launchable or is disabled.",
                package_name=target_app.package_name,
            )

        act = activity_name or target_app.main_activity
        self._foreground = ForegroundAppInfo(
            package_name=target_app.package_name,
            activity_name=act,
            window_title=target_app.app_name,
            source="mock",
        )
        self._emit_ui_event(
            "window_changed",
            package_name=target_app.package_name,
            class_name=act,
            text=target_app.app_name,
        )
        return ActionDispatchResult(
            ok=True,
            message=f"Launched {target_app.app_name} ({target_app.package_name}).",
            package_name=target_app.package_name,
            activity_name=act,
        )

    async def get_foreground_app(self) -> ForegroundAppInfo:
        return self._foreground

    async def open_app_settings(self, package_name: str) -> ActionDispatchResult:
        installed = any(app.package_name == package_name for app in self._apps)
        if not installed:
            return ActionDispatchResult(
                ok=False,
                message=f"Package '{package_name}' is not installed.",
                package_name=package_name,
            )
        self._foreground = ForegroundAppInfo(
            package_name="com.android.settings",
            activity_name="com.android.settings.applications.InstalledAppDetails",
            window_title=f"App info - {package_name}",
            source="mock",
        )
        return ActionDispatchResult(
            ok=True,
            message=f"Opened Android app settings for {package_name}.",
            package_name="com.android.settings",
            activity_name="com.android.settings.applications.InstalledAppDetails",
            details={"target_package": package_name},
        )

    async def launch_deep_link(
        self,
        *,
        uri: str,
        package_name: str | None = None,
        action: str | None = None,
    ) -> ActionDispatchResult:
        parsed = urlparse(uri)
        scheme = parsed.scheme.lower()
        resolved_pkg = package_name
        if not resolved_pkg:
            if scheme in {"http", "https"}:
                resolved_pkg = "com.android.chrome"
            elif scheme == "tel":
                resolved_pkg = "com.google.android.dialer"
            elif scheme in {"sms", "smsto"}:
                resolved_pkg = "com.google.android.apps.messaging"
            elif scheme == "whatsapp":
                resolved_pkg = "com.whatsapp"
            else:
                resolved_pkg = "com.android.chrome"

        self._last_deep_link = {"uri": uri, "package_name": resolved_pkg, "action": action}
        self._foreground = ForegroundAppInfo(
            package_name=resolved_pkg,
            activity_name=f"{resolved_pkg}.DeepLinkActivity",
            window_title=uri,
            source="mock",
        )
        return ActionDispatchResult(
            ok=True,
            message=f"Dispatched deep link '{uri}' to {resolved_pkg}.",
            package_name=resolved_pkg,
            activity_name=f"{resolved_pkg}.DeepLinkActivity",
            details={"uri": uri, "action": action or "android.intent.action.VIEW"},
        )

    # --- Set 2: UI understanding ---

    def _build_raw_tree(self) -> UiNode:
        pkg = self._foreground.package_name or "com.google.android.apps.nexuslauncher"
        if pkg == "com.google.android.apps.messaging":
            return UiNode(
                element_id="raw_0",
                class_name="android.widget.FrameLayout",
                package_name=pkg,
                bounds=BoundsRect(left=0, top=0, right=1080, bottom=2400),
                structural_path="0",
                children=[
                    UiNode(
                        element_id="raw_1",
                        class_name="android.widget.LinearLayout",
                        package_name=pkg,
                        bounds=BoundsRect(left=0, top=80, right=1080, bottom=2400),
                        structural_path="0.0",
                        children=[
                            UiNode(
                                element_id="raw_2",
                                class_name="android.widget.TextView",
                                package_name=pkg,
                                resource_id=f"{pkg}:id/toolbar_title",
                                text="Messages",
                                bounds=BoundsRect(left=48, top=110, right=400, bottom=180),
                                structural_path="0.0.0",
                            ),
                            UiNode(
                                element_id="raw_3",
                                class_name="android.widget.EditText",
                                package_name=pkg,
                                resource_id=f"{pkg}:id/search_box",
                                text=self._screen_texts["search_box"],
                                hint_text="Search conversations",
                                content_description="Search messages",
                                bounds=BoundsRect(left=48, top=200, right=1032, bottom=310),
                                clickable=True,
                                editable=True,
                                focusable=True,
                                focused=True,
                                actions=["click", "focus", "set_text", "copy", "paste"],
                                structural_path="0.0.1",
                            ),
                            UiNode(
                                element_id="raw_4",
                                class_name="androidx.recyclerview.widget.RecyclerView",
                                package_name=pkg,
                                resource_id=f"{pkg}:id/conversation_list",
                                bounds=BoundsRect(left=0, top=330, right=1080, bottom=2000),
                                scrollable=True,
                                actions=["scroll_forward", "scroll_backward"],
                                structural_path="0.0.2",
                                children=[
                                    UiNode(
                                        element_id="raw_5",
                                        class_name="android.view.ViewGroup",
                                        package_name=pkg,
                                        resource_id=f"{pkg}:id/conversation_item_1",
                                        content_description="Conversation with Alice",
                                        bounds=BoundsRect(left=24, top=340, right=1056, bottom=520),
                                        clickable=True,
                                        long_clickable=True,
                                        actions=["click", "long_click"],
                                        structural_path="0.0.2.0",
                                        children=[
                                            UiNode(
                                                element_id="raw_6",
                                                class_name="android.widget.TextView",
                                                package_name=pkg,
                                                resource_id=f"{pkg}:id/conversation_name",
                                                text="Alice",
                                                bounds=BoundsRect(left=160, top=360, right=600, bottom=420),
                                                structural_path="0.0.2.0.0",
                                            ),
                                            UiNode(
                                                element_id="raw_7",
                                                class_name="android.widget.TextView",
                                                package_name=pkg,
                                                resource_id=f"{pkg}:id/conversation_snippet",
                                                text="See you at 6pm!",
                                                bounds=BoundsRect(left=160, top=430, right=900, bottom=490),
                                                structural_path="0.0.2.0.1",
                                            ),
                                        ],
                                    ),
                                    UiNode(
                                        element_id="raw_8",
                                        class_name="android.widget.TextView",
                                        package_name=pkg,
                                        resource_id=f"{pkg}:id/hidden_debug_tag",
                                        text="invisible-node",
                                        visible=False,
                                        bounds=BoundsRect(left=0, top=0, right=0, bottom=0),
                                        structural_path="0.0.2.1",
                                    ),
                                ],
                            ),
                            UiNode(
                                element_id="raw_9",
                                class_name="android.widget.Button",
                                package_name=pkg,
                                resource_id=f"{pkg}:id/start_chat_fab",
                                text="Start chat",
                                content_description="Start chat",
                                bounds=BoundsRect(left=680, top=2080, right=1032, bottom=2220),
                                clickable=True,
                                focusable=True,
                                actions=["click", "focus"],
                                structural_path="0.0.3",
                            ),
                        ],
                    )
                ],
            )

        if pkg == "com.android.settings":
            return UiNode(
                element_id="raw_0",
                class_name="android.widget.FrameLayout",
                package_name=pkg,
                bounds=BoundsRect(left=0, top=0, right=1080, bottom=2400),
                structural_path="0",
                children=[
                    UiNode(
                        element_id="raw_1",
                        class_name="android.widget.TextView",
                        package_name=pkg,
                        resource_id="com.android.settings:id/homepage_title",
                        text="Settings",
                        bounds=BoundsRect(left=48, top=120, right=400, bottom=200),
                        structural_path="0.0",
                    ),
                    UiNode(
                        element_id="raw_2",
                        class_name="android.widget.Switch",
                        package_name=pkg,
                        resource_id="com.android.settings:id/wifi_switch",
                        text="Wi-Fi",
                        state_description=self._screen_texts["wifi_enabled"],
                        checkable=True,
                        checked=self._screen_texts["wifi_enabled"] == "ON",
                        clickable=True,
                        actions=["click", "focus"],
                        bounds=BoundsRect(left=48, top=280, right=1032, bottom=400),
                        structural_path="0.1",
                    ),
                    UiNode(
                        element_id="raw_3",
                        class_name="android.widget.EditText",
                        package_name=pkg,
                        resource_id="com.android.settings:id/admin_pin",
                        text="[REDACTED_PASSWORD]",
                        is_password=True,
                        editable=True,
                        clickable=True,
                        focusable=True,
                        bounds=BoundsRect(left=48, top=440, right=1032, bottom=560),
                        actions=["click", "focus", "set_text"],
                        structural_path="0.2",
                    ),
                ],
            )

        return UiNode(
            element_id="raw_0",
            class_name="android.widget.FrameLayout",
            package_name=pkg,
            bounds=BoundsRect(left=0, top=0, right=1080, bottom=2400),
            structural_path="0",
            children=[
                UiNode(
                    element_id="raw_1",
                    class_name="android.widget.LinearLayout",
                    package_name=pkg,
                    bounds=BoundsRect(left=0, top=100, right=1080, bottom=2300),
                    structural_path="0.0",
                    children=[
                        UiNode(
                            element_id="raw_2",
                            class_name="android.widget.TextView",
                            package_name=pkg,
                            resource_id=f"{pkg}:id/workspace_title",
                            text=self._foreground.window_title or "Home",
                            bounds=BoundsRect(left=64, top=140, right=500, bottom=220),
                            structural_path="0.0.0",
                        ),
                        UiNode(
                            element_id="raw_3",
                            class_name="android.widget.Button",
                            package_name=pkg,
                            resource_id=f"{pkg}:id/app_messages",
                            text="Messages",
                            content_description="Messages",
                            clickable=True,
                            focusable=True,
                            actions=["click", "long_click", "focus"],
                            bounds=BoundsRect(left=80, top=1800, right=280, bottom=2000),
                            structural_path="0.0.1",
                        ),
                        UiNode(
                            element_id="raw_4",
                            class_name="android.widget.Button",
                            package_name=pkg,
                            resource_id=f"{pkg}:id/app_settings",
                            text="Settings",
                            content_description="Settings",
                            clickable=True,
                            focusable=True,
                            actions=["click", "long_click", "focus"],
                            bounds=BoundsRect(left=320, top=1800, right=520, bottom=2000),
                            structural_path="0.0.2",
                        ),
                    ],
                )
            ],
        )

    @staticmethod
    def _is_meaningful_node(node: UiNode) -> bool:
        has_label = bool(
            (node.text and node.text.strip())
            or (node.content_description and node.content_description.strip())
            or (node.state_description and node.state_description.strip())
        )
        interactive = (
            node.clickable
            or node.long_clickable
            or node.editable
            or node.scrollable
            or node.checkable
            or node.focusable
        )
        if interactive or has_label:
            return True
        return node.class_name not in LAYOUT_WRAPPER_CLASSES

    def _transform_tree(
        self,
        node: UiNode,
        *,
        raw: bool,
        max_depth: int,
        include_invisible: bool,
        depth: int = 0,
        is_root: bool = True,
    ) -> list[UiNode]:
        if not include_invisible and not node.visible:
            return []
        if depth > max_depth:
            return []

        transformed_children: list[UiNode] = []
        if depth < max_depth:
            for child in node.children:
                transformed_children.extend(
                    self._transform_tree(
                        child,
                        raw=raw,
                        max_depth=max_depth,
                        include_invisible=include_invisible,
                        depth=depth + 1,
                        is_root=False,
                    )
                )

        if raw or is_root or self._is_meaningful_node(node):
            return [node.model_copy(update={"children": transformed_children})]
        return transformed_children

    @staticmethod
    def _assign_snapshot_ids(root: UiNode) -> int:
        counter = 0

        def walk(n: UiNode) -> None:
            nonlocal counter
            counter += 1
            n.element_id = f"el_{counter}"
            if n.is_password and n.text not in (None, "", "[REDACTED_PASSWORD]"):
                n.text = "[REDACTED_PASSWORD]"
            for child in n.children:
                walk(child)

        walk(root)
        return counter

    @staticmethod
    def _flatten_with_parents(
        root: UiNode | None,
    ) -> tuple[dict[str, UiNode], dict[str, UiNode | None]]:
        nodes: dict[str, UiNode] = {}
        parents: dict[str, UiNode | None] = {}
        if root is None:
            return nodes, parents

        def walk(n: UiNode, parent: UiNode | None) -> None:
            nodes[n.element_id] = n
            parents[n.element_id] = parent
            for child in n.children:
                walk(child, n)

        walk(root, None)
        return nodes, parents

    async def get_ui_tree(
        self,
        *,
        raw: bool = False,
        max_depth: int = 15,
        include_invisible: bool = False,
        window_id: int | None = None,
    ) -> UiTreeSnapshot:
        raw_root = self._build_raw_tree()
        transformed = self._transform_tree(
            raw_root,
            raw=raw,
            max_depth=max(0, max_depth),
            include_invisible=include_invisible,
            depth=0,
            is_root=True,
        )
        root = transformed[0] if transformed else None
        node_count = self._assign_snapshot_ids(root) if root else 0
        self._snapshot_seq += 1
        snap_id = f"snap_{self._snapshot_seq}"
        snap = UiTreeSnapshot(
            snapshot_id=snap_id,
            package_name=self._foreground.package_name,
            activity_name=self._foreground.activity_name,
            window_id=window_id or 1,
            window_title=self._foreground.window_title,
            blocked_by_policy=False,
            node_count=node_count,
            root=root,
        )
        self._snapshots[snap_id] = snap
        while len(self._snapshots) > 15:
            self._snapshots.popitem(last=False)
        return snap

    def _resolve_snapshot(self, snapshot_id: str | None) -> UiTreeSnapshot | None:
        if snapshot_id is None:
            return None
        snap = self._snapshots.get(snapshot_id)
        if snap is None:
            raise BridgeError(f"Snapshot '{snapshot_id}' not found or expired.")
        return snap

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
        snap = self._resolve_snapshot(snapshot_id) or await self.get_ui_tree()
        nodes, _ = self._flatten_with_parents(snap.root)

        def matches_str(actual: str | None, expected: str | None) -> bool:
            if expected is None:
                return True
            if actual is None:
                return False
            return actual == expected if exact else expected.lower() in actual.lower()

        matched: list[UiNode] = []
        for node in nodes.values():
            if not matches_str(node.text, text):
                continue
            if not matches_str(node.content_description, content_description):
                continue
            if not matches_str(node.resource_id, resource_id):
                continue
            if not matches_str(node.class_name, class_name):
                continue
            if clickable is not None and node.clickable != clickable:
                continue
            if editable is not None and node.editable != editable:
                continue
            if scrollable is not None and node.scrollable != scrollable:
                continue
            if enabled is not None and node.enabled != enabled:
                continue
            if checked is not None and node.checked != checked:
                continue
            matched.append(node.model_copy(update={"children": []}))
            if len(matched) >= max(1, limit):
                break
        return snap.snapshot_id, matched

    def _find_node_in_snapshot(
        self, element_id: str, snapshot_id: str | None
    ) -> tuple[UiTreeSnapshot, UiNode, UiNode | None]:
        snap = self._resolve_snapshot(snapshot_id)
        if snap is None:
            if not self._snapshots:
                raise BridgeError("No UI snapshot captured yet. Call get_ui_tree first.")
            snap = next(reversed(self._snapshots.values()))
        nodes, parents = self._flatten_with_parents(snap.root)
        node = nodes.get(element_id)
        if node is None:
            raise BridgeError(
                f"Element '{element_id}' not found in snapshot '{snap.snapshot_id}'."
            )
        return snap, node, parents.get(element_id)

    @staticmethod
    def _build_action_infos(node: UiNode) -> list[UiActionInfo]:
        infos: list[UiActionInfo] = []
        for name in node.actions:
            aid, label, args = ACTION_NAME_TO_ID.get(name, (0, name, []))
            infos.append(UiActionInfo(id=aid, name=name, label=label, arguments=args))
        return infos

    async def get_element_details(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
    ) -> ElementDetailsResult:
        snap, node, parent = self._find_node_in_snapshot(element_id, snapshot_id)
        return ElementDetailsResult(
            snapshot_id=snap.snapshot_id,
            element=node.model_copy(update={"children": []}),
            parent=parent.model_copy(update={"children": []}) if parent else None,
            children=[c.model_copy(update={"children": []}) for c in node.children],
            available_actions=self._build_action_infos(node),
        )

    async def get_focused_element(self) -> FocusedElementResult:
        snap = await self.get_ui_tree()
        nodes, _ = self._flatten_with_parents(snap.root)
        for node in nodes.values():
            if node.focused:
                return FocusedElementResult(
                    snapshot_id=snap.snapshot_id,
                    focused_element=node.model_copy(update={"children": []}),
                    focus_type="input" if node.editable else "accessibility",
                )
        return FocusedElementResult(
            snapshot_id=snap.snapshot_id,
            focused_element=None,
            focus_type="none",
        )

    async def get_window_info(self, *, include_all_windows: bool = False) -> WindowInfoResult:
        active = WindowMetadata(
            window_id=1,
            title=self._foreground.window_title,
            package_name=self._foreground.package_name,
            window_type="application",
            layer=1,
            active=True,
            focused=True,
            bounds=BoundsRect(left=0, top=0, right=1080, bottom=2400),
        )
        windows = [active]
        if include_all_windows:
            windows.extend(
                [
                    WindowMetadata(
                        window_id=2,
                        title="StatusBar",
                        package_name="com.android.systemui",
                        window_type="system",
                        layer=2,
                        active=False,
                        focused=False,
                        bounds=BoundsRect(left=0, top=0, right=1080, bottom=80),
                    ),
                    WindowMetadata(
                        window_id=3,
                        title="NavigationBar",
                        package_name="com.android.systemui",
                        window_type="system",
                        layer=3,
                        active=False,
                        focused=False,
                        bounds=BoundsRect(left=0, top=2280, right=1080, bottom=2400),
                    ),
                ]
            )
        return WindowInfoResult(active_window=active, windows=windows)

    async def get_available_actions(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
    ) -> tuple[str, list[UiActionInfo]]:
        snap, node, _ = self._find_node_in_snapshot(element_id, snapshot_id)
        return snap.snapshot_id, self._build_action_infos(node)

    async def get_ui_diff(
        self,
        *,
        from_snapshot_id: str | None = None,
        to_snapshot_id: str | None = None,
    ) -> UiDiffResult:
        if to_snapshot_id is not None:
            to_snap = self._resolve_snapshot(to_snapshot_id)
        else:
            to_snap = await self.get_ui_tree()

        if from_snapshot_id is not None:
            from_snap = self._resolve_snapshot(from_snapshot_id)
        else:
            keys = list(self._snapshots.keys())
            idx = keys.index(to_snap.snapshot_id)
            if idx == 0:
                from_snap = to_snap
            else:
                from_snap = self._snapshots[keys[idx - 1]]

        assert from_snap is not None and to_snap is not None
        from_nodes, _ = self._flatten_with_parents(from_snap.root)
        to_nodes, _ = self._flatten_with_parents(to_snap.root)

        def key_of(n: UiNode) -> str:
            return f"{n.package_name or ''}|{n.structural_path}|{n.resource_id or ''}|{n.class_name or ''}"

        from_by_key = {key_of(n): n for n in from_nodes.values()}
        to_by_key = {key_of(n): n for n in to_nodes.values()}

        added = [
            n.model_copy(update={"children": []})
            for k, n in to_by_key.items()
            if k not in from_by_key
        ]
        removed = [
            n.model_copy(update={"children": []})
            for k, n in from_by_key.items()
            if k not in to_by_key
        ]
        modified: list[UiDiffChange] = []
        for k, after in to_by_key.items():
            before = from_by_key.get(k)
            if before is None:
                continue
            b_diff: dict[str, Any] = {}
            a_diff: dict[str, Any] = {}
            for field in ("text", "content_description", "checked", "enabled", "focused", "bounds"):
                bv = getattr(before, field)
                av = getattr(after, field)
                if bv != av:
                    b_diff[field] = bv.model_dump() if hasattr(bv, "model_dump") else bv
                    a_diff[field] = av.model_dump() if hasattr(av, "model_dump") else av
            if b_diff:
                modified.append(
                    UiDiffChange(
                        key=k,
                        element_id=after.element_id,
                        class_name=after.class_name,
                        resource_id=after.resource_id,
                        before=b_diff,
                        after=a_diff,
                    )
                )

        window_changed = from_snap.package_name != to_snap.package_name
        summary = (
            f"package {'changed ' + str(from_snap.package_name) + ' -> ' + str(to_snap.package_name) if window_changed else 'unchanged'}; "
            f"+{len(added)} added, -{len(removed)} removed, ~{len(modified)} modified"
        )
        return UiDiffResult(
            from_snapshot_id=from_snap.snapshot_id,
            to_snapshot_id=to_snap.snapshot_id,
            window_changed=window_changed,
            from_package=from_snap.package_name,
            to_package=to_snap.package_name,
            added=added,
            removed=removed,
            modified=modified,
            summary=summary,
        )

    # --- Set 3: Touch and navigation ---

    def _next_action_id(self) -> str:
        self._action_seq += 1
        return f"act_{self._action_seq}"

    def _resolve_actionable_node(
        self,
        element_id: str,
        snapshot_id: str | None,
        *,
        predicate,
        fallback_to_ancestor: bool,
    ) -> tuple[UiTreeSnapshot, UiNode]:
        snap, node, parent = self._find_node_in_snapshot(element_id, snapshot_id)
        if predicate(node):
            return snap, node
        if not fallback_to_ancestor:
            raise BridgeError(f"Element '{element_id}' does not support requested action.")
        _, parents = self._flatten_with_parents(snap.root)
        cur = parent
        while cur is not None:
            if predicate(cur):
                return snap, cur
            cur = parents.get(cur.element_id)
        raise BridgeError(
            f"Neither '{element_id}' nor any ancestor supports the requested action."
        )

    async def click_element(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
        fallback_to_ancestor: bool = True,
    ) -> TouchActionResult:
        pre_pkg = self._foreground.package_name
        pre_seq = self._ui_event_seq
        snap, target = self._resolve_actionable_node(
            element_id,
            snapshot_id,
            predicate=lambda n: n.clickable or "click" in n.actions,
            fallback_to_ancestor=fallback_to_ancestor,
        )
        events: list[UiEvent] = [
            self._emit_ui_event("view_clicked", class_name=target.class_name, text=target.text)
        ]
        rid = target.resource_id or ""
        if rid.endswith("app_messages"):
            self._nav_stack.append(self._foreground)
            await self.launch_app(package_name="com.google.android.apps.messaging")
            events.append(self._ui_events[-1])
        elif rid.endswith("app_settings"):
            self._nav_stack.append(self._foreground)
            await self.launch_app(package_name="com.android.settings")
            events.append(self._ui_events[-1])
        elif rid.endswith("wifi_switch"):
            self._screen_texts["wifi_enabled"] = (
                "OFF" if self._screen_texts["wifi_enabled"] == "ON" else "ON"
            )
            events.append(self._emit_ui_event("state_changed", class_name=target.class_name, text=self._screen_texts["wifi_enabled"]))
        return self._record_touch_observation(
            TouchActionResult(
                ok=True,
                action="click",
                message=f"Clicked element '{target.element_id}' ({target.text or target.content_description or target.resource_id or target.class_name}).",
                dispatched=True,
                action_id=self._next_action_id(),
                snapshot_id=snap.snapshot_id,
                element_id=element_id,
                resolved_element_id=target.element_id,
                package_name=self._foreground.package_name,
            ),
            pre_pkg=pre_pkg,
            pre_seq=pre_seq,
            events=events,
        )

    async def long_click_element(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
        fallback_to_ancestor: bool = True,
    ) -> TouchActionResult:
        pre_pkg = self._foreground.package_name
        pre_seq = self._ui_event_seq
        snap, target = self._resolve_actionable_node(
            element_id,
            snapshot_id,
            predicate=lambda n: n.long_clickable or "long_click" in n.actions,
            fallback_to_ancestor=fallback_to_ancestor,
        )
        ev = self._emit_ui_event("view_clicked", class_name=target.class_name, text=target.text)
        return self._record_touch_observation(
            TouchActionResult(
                ok=True,
                action="long_click",
                message=f"Long-clicked element '{target.element_id}'.",
                dispatched=True,
                action_id=self._next_action_id(),
                snapshot_id=snap.snapshot_id,
                element_id=element_id,
                resolved_element_id=target.element_id,
                package_name=self._foreground.package_name,
            ),
            pre_pkg=pre_pkg,
            pre_seq=pre_seq,
            events=[ev],
        )

    async def set_text(
        self,
        element_id: str,
        text: str,
        *,
        snapshot_id: str | None = None,
        clear_first: bool = True,
        submit: bool = False,
    ) -> TouchActionResult:
        pre_pkg = self._foreground.package_name
        pre_seq = self._ui_event_seq
        snap, target, _ = self._find_node_in_snapshot(element_id, snapshot_id)
        if not target.editable and "set_text" not in target.actions:
            raise BridgeError(f"Element '{element_id}' is not editable.")
        rid = target.resource_id or ""
        if rid.endswith("search_box"):
            self._screen_texts["search_box"] = text if clear_first else self._screen_texts["search_box"] + text
        elif rid.endswith("admin_pin"):
            self._screen_texts["password_field"] = text
        else:
            self._screen_texts["message_input"] = text if clear_first else self._screen_texts["message_input"] + text
        ev = self._emit_ui_event(
            "text_changed",
            class_name=target.class_name,
            text="[REDACTED]" if target.is_password else text,
        )
        return self._record_touch_observation(
            TouchActionResult(
                ok=True,
                action="set_text",
                message=f"Entered text into '{element_id}'." + (" (submitted)" if submit else ""),
                dispatched=True,
                action_id=self._next_action_id(),
                snapshot_id=snap.snapshot_id,
                element_id=element_id,
                resolved_element_id=element_id,
                package_name=self._foreground.package_name,
                details={"submitted": submit, "is_password": target.is_password},
            ),
            pre_pkg=pre_pkg,
            pre_seq=pre_seq,
            events=[ev],
        )

    async def scroll_element(
        self,
        *,
        element_id: str | None = None,
        direction: str = "down",
        snapshot_id: str | None = None,
    ) -> TouchActionResult:
        pre_pkg = self._foreground.package_name
        pre_seq = self._ui_event_seq
        snap = self._resolve_snapshot(snapshot_id) or await self.get_ui_tree()
        nodes, _ = self._flatten_with_parents(snap.root)
        target = None
        if element_id:
            target = nodes.get(element_id)
            if target is None:
                raise BridgeError(f"Element '{element_id}' not found in snapshot '{snap.snapshot_id}'.")
            if not target.scrollable:
                raise BridgeError(f"Element '{element_id}' is not scrollable.")
        else:
            for n in nodes.values():
                if n.scrollable:
                    target = n
                    break
            if target is None:
                raise BridgeError("No scrollable container found on the active screen.")

        delta = 1 if direction in {"down", "forward", "right"} else -1
        self._scroll_offset = max(0, self._scroll_offset + delta)
        ev = self._emit_ui_event("scroll_changed", class_name=target.class_name)
        return self._record_touch_observation(
            TouchActionResult(
                ok=True,
                action="scroll",
                message=f"Scrolled '{target.element_id}' {direction}.",
                dispatched=True,
                action_id=self._next_action_id(),
                snapshot_id=snap.snapshot_id,
                element_id=element_id or target.element_id,
                resolved_element_id=target.element_id,
                package_name=self._foreground.package_name,
                details={"direction": direction, "scroll_offset": self._scroll_offset},
            ),
            pre_pkg=pre_pkg,
            pre_seq=pre_seq,
            events=[ev],
        )

    async def tap_coordinates(self, x: int, y: int) -> TouchActionResult:
        pre_pkg = self._foreground.package_name
        pre_seq = self._ui_event_seq
        if not (0 <= x < self._display_width and 0 <= y < self._display_height):
            raise BridgeError(
                f"Coordinates ({x}, {y}) outside display bounds {self._display_width}x{self._display_height}."
            )
        ev = self._emit_ui_event("content_changed")
        return self._record_touch_observation(
            TouchActionResult(
                ok=True,
                action="tap_coordinates",
                message=f"Tapped coordinates ({x}, {y}).",
                dispatched=True,
                action_id=self._next_action_id(),
                package_name=self._foreground.package_name,
                details={"x": x, "y": y},
            ),
            pre_pkg=pre_pkg,
            pre_seq=pre_seq,
            events=[ev],
        )

    async def swipe(
        self,
        start_x: int,
        start_y: int,
        end_x: int,
        end_y: int,
        duration_ms: int = 300,
    ) -> TouchActionResult:
        pre_pkg = self._foreground.package_name
        pre_seq = self._ui_event_seq
        for px, py in ((start_x, start_y), (end_x, end_y)):
            if not (0 <= px < self._display_width and 0 <= py < self._display_height):
                raise BridgeError(
                    f"Swipe point ({px}, {py}) outside display bounds {self._display_width}x{self._display_height}."
                )
        ev = self._emit_ui_event("scroll_changed")
        return self._record_touch_observation(
            TouchActionResult(
                ok=True,
                action="swipe",
                message=f"Swiped ({start_x},{start_y}) -> ({end_x},{end_y}) in {duration_ms}ms.",
                dispatched=True,
                action_id=self._next_action_id(),
                package_name=self._foreground.package_name,
                details={
                    "start_x": start_x,
                    "start_y": start_y,
                    "end_x": end_x,
                    "end_y": end_y,
                    "duration_ms": duration_ms,
                },
            ),
            pre_pkg=pre_pkg,
            pre_seq=pre_seq,
            events=[ev],
        )

    async def global_action(self, action: str) -> TouchActionResult:
        pre_pkg = self._foreground.package_name
        pre_seq = self._ui_event_seq
        if action == "back":
            if self._nav_stack:
                self._foreground = self._nav_stack.pop()
            else:
                self._foreground = ForegroundAppInfo(
                    package_name="com.google.android.apps.nexuslauncher",
                    activity_name="com.google.android.nexuslauncher.NexusLauncherActivity",
                    window_title="Home",
                    source="mock",
                )
        elif action == "home":
            self._nav_stack.clear()
            self._foreground = ForegroundAppInfo(
                package_name="com.google.android.apps.nexuslauncher",
                activity_name="com.google.android.nexuslauncher.NexusLauncherActivity",
                window_title="Home",
                source="mock",
            )
        elif action in {"recents", "notifications", "quick_settings"}:
            self._last_system_panel = action
        else:
            raise BridgeError(f"Unsupported global action '{action}'.")
        ev = self._emit_ui_event("window_changed", text=self._foreground.window_title)
        return self._record_touch_observation(
            TouchActionResult(
                ok=True,
                action=action,
                message=f"Dispatched global action '{action}'.",
                dispatched=True,
                action_id=self._next_action_id(),
                package_name=self._foreground.package_name,
            ),
            pre_pkg=pre_pkg,
            pre_seq=pre_seq,
            events=[ev],
        )

    # --- Set 4: Events and observation ---

    async def get_ui_events(
        self,
        *,
        since_seq: int = 0,
        event_types: list[str] | None = None,
        package_name: str | None = None,
        limit: int = 50,
    ) -> UiEventsBatch:
        type_set = set(event_types) if event_types else None
        filtered = [
            ev
            for ev in self._ui_events
            if ev.seq > since_seq
            and (type_set is None or ev.event_type in type_set)
            and (package_name is None or ev.package_name == package_name)
        ][: max(1, limit)]
        return UiEventsBatch(latest_seq=self._ui_event_seq, events=filtered)

    async def wait_for_ui_change(
        self,
        *,
        since_seq: int | None = None,
        event_types: list[str] | None = None,
        package_name: str | None = None,
        timeout_ms: int = 5000,
        settle_ms: int = 200,
    ) -> UiEventsBatch:
        baseline = self._ui_event_seq if since_seq is None else since_seq
        batch = await self.get_ui_events(
            since_seq=baseline,
            event_types=event_types,
            package_name=package_name,
            limit=50,
        )
        if batch.events:
            return batch
        await asyncio.sleep(min(0.05, max(0.0, timeout_ms / 1000.0)))
        return await self.get_ui_events(
            since_seq=baseline,
            event_types=event_types,
            package_name=package_name,
            limit=50,
        )

    async def get_notification_events(
        self,
        *,
        since_seq: int = 0,
        package_name: str | None = None,
        active_only: bool = True,
        limit: int = 30,
    ) -> NotificationEventsBatch:
        filtered = [
            n
            for n in self._notifications
            if n.seq > since_seq
            and (package_name is None or n.package_name == package_name)
            and (not active_only or n.status == "posted")
        ][: max(1, limit)]
        return NotificationEventsBatch(
            latest_seq=self._notif_seq,
            listener_enabled=True,
            events=filtered,
        )

    async def get_action_result(
        self,
        action_id: str | None = None,
        *,
        wait_settle_ms: int = 250,
    ) -> ActionObservationResult:
        if action_id is None:
            if not self._action_records:
                raise BridgeError("No actions have been dispatched yet.")
            last_id = list(self._action_records.keys())[-1]
            return self._action_records[last_id]
        rec = self._action_records.get(action_id)
        if rec is None:
            raise BridgeError(f"Action '{action_id}' not found.")
        return rec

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
        snap = await self.get_ui_tree()
        checks: list[str] = []
        reasons: list[str] = []
        passed = True

        if expected_package:
            pkg_ok = snap.package_name == expected_package
            checks.append(f"package=={expected_package}:{'pass' if pkg_ok else f'fail({snap.package_name})'}")
            if not pkg_ok:
                passed = False
                reasons.append(f"Expected package '{expected_package}', got '{snap.package_name}'.")

        if any([text, content_description, resource_id]):
            _, matches = await self.find_elements(
                text=text,
                content_description=content_description,
                resource_id=resource_id,
                exact=exact,
                snapshot_id=snap.snapshot_id,
                limit=20,
            )
            if state == "absent":
                state_ok = len(matches) == 0
            elif state == "present":
                state_ok = len(matches) > 0
            elif state == "enabled":
                state_ok = any(m.enabled for m in matches)
            elif state == "focused":
                state_ok = any(m.focused for m in matches)
            elif state == "checked":
                state_ok = any(m.checked for m in matches)
            else:
                raise BridgeError(f"Unsupported condition state '{state}'.")
            checks.append(f"element[{state}]:{'pass' if state_ok else f'fail(matches={len(matches)})'}")
            if not state_ok:
                passed = False
                reasons.append(f"Element condition state='{state}' was not satisfied.")

        return VerifyUiConditionResult(
            ok=True,
            passed=passed,
            snapshot_id=snap.snapshot_id,
            active_package=snap.package_name,
            checks=checks,
            reason="; ".join(reasons) if reasons else None,
        )

    # --- Set 5: Native Android integrations ---

    async def search_contacts(self, query: str, *, limit: int = 10) -> list[ContactMatch]:
        q = query.strip().lower()
        if not q:
            return []
        hits = []
        for c in self._contacts:
            hay = " ".join(
                [c.display_name, c.nickname or "", *c.phone_numbers, *c.emails]
            ).lower()
            if q in hay:
                hits.append(c)
                if len(hits) >= max(1, limit):
                    break
        return hits

    async def dial_contact(
        self,
        *,
        phone_number: str | None = None,
        contact_name: str | None = None,
    ) -> ActionDispatchResult:
        number = phone_number.strip() if phone_number else None
        if not number:
            if not contact_name:
                return ActionDispatchResult(ok=False, message="Provide phone_number or contact_name.")
            matches = await self.search_contacts(contact_name, limit=5)
            with_phone = [m for m in matches if m.phone_numbers]
            if not with_phone:
                return ActionDispatchResult(ok=False, message=f"No contact with a phone number matched '{contact_name}'.")
            number = with_phone[0].phone_numbers[0]
        self._foreground = ForegroundAppInfo(
            package_name="com.google.android.dialer",
            activity_name="com.google.android.dialer.DialtactsActivity",
            window_title="Phone",
            source="mock",
        )
        return ActionDispatchResult(
            ok=True,
            message=f"Opened dialer with {number}.",
            package_name="com.google.android.dialer",
            details={"phone_number": number},
        )

    async def read_notifications(
        self,
        *,
        package_name: str | None = None,
        include_ongoing: bool = False,
        limit: int = 20,
    ) -> NotificationEventsBatch:
        filtered = [
            n
            for n in self._notifications
            if n.status == "posted"
            and (include_ongoing or not n.ongoing)
            and (package_name is None or n.package_name == package_name)
        ][: max(1, limit)]
        return NotificationEventsBatch(
            latest_seq=self._notif_seq,
            listener_enabled=True,
            events=filtered,
        )

    async def reply_to_notification(
        self,
        *,
        notification_key: str,
        reply_text: str,
    ) -> ActionDispatchResult:
        target = next((n for n in self._notifications if n.key == notification_key), None)
        if target is None:
            return ActionDispatchResult(
                ok=False,
                message=f"Active notification '{notification_key}' not found.",
            )
        if not target.has_reply_action:
            return ActionDispatchResult(
                ok=False,
                message=f"Notification '{notification_key}' does not expose a RemoteInput reply action.",
                package_name=target.package_name,
            )
        self._notification_replies.append(
            {"notification_key": notification_key, "reply_text": reply_text}
        )
        return ActionDispatchResult(
            ok=True,
            message=f"Sent RemoteInput reply to {target.package_name}.",
            package_name=target.package_name,
            details={"notification_key": notification_key},
        )

    async def prepare_sms(
        self,
        *,
        recipient: str | None = None,
        contact_name: str | None = None,
        body: str = "",
    ) -> ActionDispatchResult:
        number = recipient.strip() if recipient else None
        if not number:
            if not contact_name:
                return ActionDispatchResult(ok=False, message="Provide recipient or contact_name.")
            matches = await self.search_contacts(contact_name, limit=5)
            with_phone = [m for m in matches if m.phone_numbers]
            if not with_phone:
                return ActionDispatchResult(ok=False, message=f"No contact matched '{contact_name}'.")
            number = with_phone[0].phone_numbers[0]
        self._foreground = ForegroundAppInfo(
            package_name="com.google.android.apps.messaging",
            activity_name="com.google.android.apps.messaging.ui.conversation.ConversationActivity",
            window_title="Messages",
            source="mock",
        )
        return ActionDispatchResult(
            ok=True,
            message=f"Opened prefilled SMS composer for review ({number}).",
            package_name="com.google.android.apps.messaging",
            details={"recipient": number, "body": body},
        )

    async def query_calendar(
        self,
        *,
        start_iso: str | None = None,
        end_iso: str | None = None,
        query: str | None = None,
        limit: int = 25,
    ) -> list[CalendarEvent]:
        q = query.strip().lower() if query else None
        out = []
        for ev in self._calendar_events:
            if q:
                hay = f"{ev.title} {ev.description or ''} {ev.location or ''}".lower()
                if q not in hay:
                    continue
            out.append(ev)
            if len(out) >= max(1, limit):
                break
        return out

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
        if mode == "prepare":
            self._foreground = ForegroundAppInfo(
                package_name="com.google.android.calendar",
                activity_name="com.android.calendar.event.EditEventActivity",
                window_title="New Event",
                source="mock",
            )
            return ActionDispatchResult(
                ok=True,
                message=f"Opened Calendar event composer for '{title}'.",
                package_name="com.google.android.calendar",
                details={"mode": "prepare", "title": title},
            )
        eid = self._next_event_id
        self._next_event_id += 1
        self._calendar_events.append(
            CalendarEvent(
                event_id=eid,
                calendar_id=calendar_id or 1,
                title=title,
                description=description,
                location=location,
                start_iso=start_iso,
                end_iso=end_iso,
            )
        )
        return ActionDispatchResult(
            ok=True,
            message=f"Created calendar event '{title}'.",
            details={"mode": "create", "event_id": str(eid)},
        )

    async def pick_document(
        self,
        *,
        mime_types: list[str] | None = None,
        allow_multiple: bool = False,
        timeout_ms: int = 60000,
    ) -> PickDocumentResult:
        docs = self._authorized_docs if allow_multiple else self._authorized_docs[:1]
        return PickDocumentResult(
            ok=True,
            cancelled=False,
            message=f"Selected {len(docs)} document(s).",
            documents=docs,
        )

    async def share_document(
        self,
        *,
        uri: str,
        mime_type: str | None = None,
        target_package: str | None = None,
        text: str | None = None,
        title: str = "Share document",
    ) -> ActionDispatchResult:
        parsed = urlparse(uri)
        if parsed.scheme.lower() != "content":
            return ActionDispatchResult(
                ok=False,
                message=f"Only authorized content:// URIs can be shared (got '{parsed.scheme}').",
            )
        return ActionDispatchResult(
            ok=True,
            message="Opened share sheet for document URI.",
            package_name=target_package,
            details={"uri": uri, "mime_type": mime_type or "*/*"},
        )

    async def open_uri(
        self,
        *,
        uri: str,
        mime_type: str | None = None,
        package_name: str | None = None,
    ) -> ActionDispatchResult:
        parsed = urlparse(uri)
        scheme = parsed.scheme.lower()
        if scheme not in {"content", "https", "http"}:
            return ActionDispatchResult(
                ok=False,
                message=f"URI scheme '{scheme}' is not permitted in open_uri.",
            )
        target_pkg = package_name or ("com.google.android.apps.docs" if scheme == "content" else "com.android.chrome")
        return ActionDispatchResult(
            ok=True,
            message=f"Opened URI via {target_pkg}.",
            package_name=target_pkg,
            details={"uri": uri},
        )

    # --- Set 7: Advanced controls ---

    async def perform_multi_step_gesture(
        self,
        strokes: list[GestureStroke],
    ) -> TouchActionResult:
        pre_pkg = self._foreground.package_name
        pre_seq = self._ui_event_seq
        if not strokes or len(strokes) > 10:
            return TouchActionResult(
                ok=False,
                action="multi_step_gesture",
                message="Provide between 1 and 10 gesture strokes.",
                dispatched=False,
                package_name=pre_pkg,
            )
        for stroke in strokes:
            if len(stroke.points) < 2:
                return TouchActionResult(
                    ok=False,
                    action="multi_step_gesture",
                    message="Each stroke requires at least 2 [x, y] points.",
                    dispatched=False,
                    package_name=pre_pkg,
                )
            for pt in stroke.points:
                if len(pt) != 2 or not (0 <= pt[0] < 1080 and 0 <= pt[1] < 2400):
                    return TouchActionResult(
                        ok=False,
                        action="multi_step_gesture",
                        message=f"Stroke point {pt} is outside display bounds 1080x2400.",
                        dispatched=False,
                        package_name=pre_pkg,
                    )
        ev = self._emit_ui_event(
            "touch_gesture",
            package_name=pre_pkg,
            text=f"multi_step:{len(strokes)} strokes",
        )
        return self._record_touch_observation(
            TouchActionResult(
                ok=True,
                action="multi_step_gesture",
                message=f"Dispatched {len(strokes)} gesture stroke(s).",
                dispatched=True,
                package_name=pre_pkg,
            ),
            pre_pkg=pre_pkg,
            pre_seq=pre_seq,
            events=[ev],
        )

    async def inspect_supported_shortcuts(
        self,
        *,
        package_name: str | None = None,
        query: str | None = None,
    ) -> list[ShortcutRoute]:
        routes = [
            ShortcutRoute(
                package_name="com.android.settings",
                app_name="Settings",
                kind="intent_view",
                label="View web links",
                action="android.intent.action.VIEW",
                schemes=["https", "http"],
            ),
            ShortcutRoute(
                package_name="com.android.chrome",
                app_name="Chrome",
                kind="intent_view",
                label="Open HTTPS URL",
                action="android.intent.action.VIEW",
                schemes=["https", "http"],
            ),
            ShortcutRoute(
                package_name="com.google.android.dialer",
                app_name="Phone",
                kind="intent_view",
                label="Dial phone number",
                action="android.intent.action.VIEW",
                schemes=["tel"],
            ),
            ShortcutRoute(
                package_name="com.whatsapp",
                app_name="WhatsApp",
                kind="launcher_shortcut",
                id="whatsapp_camera",
                label="Camera",
                activity_name="com.whatsapp.camera.CameraActivity",
            ),
        ]
        if package_name:
            routes = [r for r in routes if r.package_name == package_name]
        if query:
            q = query.strip().lower()
            routes = [
                r
                for r in routes
                if q in r.label.lower()
                or q in (r.app_name or "").lower()
                or q in r.package_name.lower()
                or any(q in s.lower() for s in r.schemes)
            ]
        return routes

    async def get_device_context(self) -> DeviceContext:
        return DeviceContext(
            sdk_int=35,
            android_release="15",
            manufacturer="motorola",
            model="Mock Android 15 Phone",
            screen_width_px=1080,
            screen_height_px=2400,
            density_dpi=420,
            orientation="portrait",
            screen_interactive=True,
            device_locked=False,
            battery_percent=85,
            is_charging=True,
            network_transport="wifi",
            accessibility_enabled=True,
            notification_listener_enabled=True,
        )

    async def request_user_intervention(
        self,
        *,
        reason: str,
        instructions: str,
        timeout_ms: int = 120000,
        wait_for_completion: bool = True,
    ) -> UserInterventionResult:
        if not wait_for_completion:
            return UserInterventionResult(
                ok=True,
                status="prompted",
                completed=False,
                message=f"Intervention prompt opened for '{reason}'. Not waiting for completion.",
            )
        return UserInterventionResult(
            ok=True,
            status="completed",
            completed=True,
            message=f"User confirmed completion for '{reason}'.",
        )
