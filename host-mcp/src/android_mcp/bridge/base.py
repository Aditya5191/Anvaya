"""Abstract DeviceBridge contract implemented by ADB HTTP/WS bridge and Mock bridge."""

from __future__ import annotations

from abc import ABC, abstractmethod
from typing import Any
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


class BridgeError(RuntimeError):
    """Raised when the Android Companion Bridge is unreachable or returns an error."""


class DeviceBridge(ABC):
    """Abstract interface to an Android device (real companion or local mock)."""

    @abstractmethod
    async def health(self) -> dict[str, Any]:
        """Return companion health and service readiness."""

    @abstractmethod
    async def list_installed_apps(
        self,
        *,
        include_system: bool = False,
        launchable_only: bool = True,
        query: str | None = None,
    ) -> list[AppInfo]:
        """List installed applications and launch availability."""

    @abstractmethod
    async def resolve_app(self, alias_or_name: str, *, limit: int = 5) -> list[AppMatch]:
        """Resolve a spoken alias, app label, or package name to installed apps."""

    @abstractmethod
    async def launch_app(
        self,
        *,
        package_name: str | None = None,
        alias_or_name: str | None = None,
        activity_name: str | None = None,
    ) -> ActionDispatchResult:
        """Open an app using its verified package or launch intent."""

    @abstractmethod
    async def get_foreground_app(self) -> ForegroundAppInfo:
        """Return current foreground package and activity."""

    @abstractmethod
    async def open_app_settings(self, package_name: str) -> ActionDispatchResult:
        """Open Android App Info settings for a package."""

    @abstractmethod
    async def launch_deep_link(
        self,
        *,
        uri: str,
        package_name: str | None = None,
        action: str | None = None,
    ) -> ActionDispatchResult:
        """Open a validated deep link URI or intent."""

    # --- Set 2: UI understanding ---

    @abstractmethod
    async def get_ui_tree(
        self,
        *,
        raw: bool = False,
        max_depth: int = 15,
        include_invisible: bool = False,
        window_id: int | None = None,
    ) -> UiTreeSnapshot:
        """Capture and return the accessible UI hierarchy."""

    @abstractmethod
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
        """Find elements matching attributes in a snapshot (returning snapshot_id, elements)."""

    @abstractmethod
    async def get_element_details(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
    ) -> ElementDetailsResult:
        """Return full element details, parent/children relationships, and actions."""

    @abstractmethod
    async def get_focused_element(self) -> FocusedElementResult:
        """Identify currently focused input or accessibility element."""

    @abstractmethod
    async def get_window_info(self, *, include_all_windows: bool = False) -> WindowInfoResult:
        """Return active window and optional interactive window list."""

    @abstractmethod
    async def get_available_actions(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
    ) -> tuple[str, list[UiActionInfo]]:
        """List supported accessibility actions on an element."""

    @abstractmethod
    async def get_ui_diff(
        self,
        *,
        from_snapshot_id: str | None = None,
        to_snapshot_id: str | None = None,
    ) -> UiDiffResult:
        """Describe UI hierarchy changes between two snapshots."""

    # --- Set 3: Touch and navigation ---

    @abstractmethod
    async def click_element(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
        fallback_to_ancestor: bool = True,
    ) -> TouchActionResult:
        """Click an accessibility node or its actionable ancestor."""

    @abstractmethod
    async def long_click_element(
        self,
        element_id: str,
        *,
        snapshot_id: str | None = None,
        fallback_to_ancestor: bool = True,
    ) -> TouchActionResult:
        """Long-click an accessibility node or its actionable ancestor."""

    @abstractmethod
    async def set_text(
        self,
        element_id: str,
        text: str,
        *,
        snapshot_id: str | None = None,
        clear_first: bool = True,
        submit: bool = False,
    ) -> TouchActionResult:
        """Set text in an editable accessibility node."""

    @abstractmethod
    async def scroll_element(
        self,
        *,
        element_id: str | None = None,
        direction: str = "down",
        snapshot_id: str | None = None,
    ) -> TouchActionResult:
        """Scroll a container (or primary scrollable view) in the given direction."""

    @abstractmethod
    async def tap_coordinates(self, x: int, y: int) -> TouchActionResult:
        """Tap validated screen coordinates via gesture dispatch."""

    @abstractmethod
    async def swipe(
        self,
        start_x: int,
        start_y: int,
        end_x: int,
        end_y: int,
        duration_ms: int = 300,
    ) -> TouchActionResult:
        """Perform a bounded swipe gesture."""

    @abstractmethod
    async def global_action(self, action: str) -> TouchActionResult:
        """Perform a global system navigation action (back, home, recents, notifications, quick_settings)."""

    # --- Set 4: Events and observation ---

    @abstractmethod
    async def get_ui_events(
        self,
        *,
        since_seq: int = 0,
        event_types: list[str] | None = None,
        package_name: str | None = None,
        limit: int = 50,
    ) -> UiEventsBatch:
        """Fetch UI accessibility events after since_seq."""

    @abstractmethod
    async def wait_for_ui_change(
        self,
        *,
        since_seq: int | None = None,
        event_types: list[str] | None = None,
        package_name: str | None = None,
        timeout_ms: int = 5000,
        settle_ms: int = 200,
    ) -> UiEventsBatch:
        """Wait until UI changes or timeout expires."""

    @abstractmethod
    async def get_notification_events(
        self,
        *,
        since_seq: int = 0,
        package_name: str | None = None,
        active_only: bool = True,
        limit: int = 30,
    ) -> NotificationEventsBatch:
        """Read authorized notification events."""

    @abstractmethod
    async def get_action_result(
        self,
        action_id: str | None = None,
        *,
        wait_settle_ms: int = 250,
    ) -> ActionObservationResult:
        """Return whether an action was dispatched and observed subsequent events."""

    @abstractmethod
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
        """Verify expected package and/or element condition on current UI."""

    # --- Set 5: Native Android integrations ---

    @abstractmethod
    async def search_contacts(self, query: str, *, limit: int = 10) -> list[ContactMatch]:
        """Resolve names and aliases through ContactsContract."""

    @abstractmethod
    async def dial_contact(
        self,
        *,
        phone_number: str | None = None,
        contact_name: str | None = None,
    ) -> ActionDispatchResult:
        """Open the dialer with a verified contact or number."""

    @abstractmethod
    async def read_notifications(
        self,
        *,
        package_name: str | None = None,
        include_ongoing: bool = False,
        limit: int = 20,
    ) -> NotificationEventsBatch:
        """Read permitted notification content."""

    @abstractmethod
    async def reply_to_notification(
        self,
        *,
        notification_key: str,
        reply_text: str,
    ) -> ActionDispatchResult:
        """Reply using an available RemoteInput notification action."""

    @abstractmethod
    async def prepare_sms(
        self,
        *,
        recipient: str | None = None,
        contact_name: str | None = None,
        body: str = "",
    ) -> ActionDispatchResult:
        """Open a prefilled SMS composer for review."""

    @abstractmethod
    async def query_calendar(
        self,
        *,
        start_iso: str | None = None,
        end_iso: str | None = None,
        query: str | None = None,
        limit: int = 25,
    ) -> list[CalendarEvent]:
        """Read permitted calendar events."""

    @abstractmethod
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
        """Prepare or create an authorized calendar event."""

    @abstractmethod
    async def pick_document(
        self,
        *,
        mime_types: list[str] | None = None,
        allow_multiple: bool = False,
        timeout_ms: int = 60000,
    ) -> PickDocumentResult:
        """Use Storage Access Framework to select document(s)."""

    @abstractmethod
    async def share_document(
        self,
        *,
        uri: str,
        mime_type: str | None = None,
        target_package: str | None = None,
        text: str | None = None,
        title: str = "Share document",
    ) -> ActionDispatchResult:
        """Share an authorized document URI through an Android intent."""

    @abstractmethod
    async def open_uri(
        self,
        *,
        uri: str,
        mime_type: str | None = None,
        package_name: str | None = None,
    ) -> ActionDispatchResult:
        """Open a validated content/web URI with appropriate grants."""

    # --- Set 7: Advanced controls ---

    @abstractmethod
    async def perform_multi_step_gesture(
        self,
        strokes: list[GestureStroke],
    ) -> TouchActionResult:
        """Execute a bounded multi-stroke touch gesture via AccessibilityService."""

    @abstractmethod
    async def inspect_supported_shortcuts(
        self,
        *,
        package_name: str | None = None,
        query: str | None = None,
    ) -> list[ShortcutRoute]:
        """List discoverable launcher shortcuts and deep-link intents."""

    @abstractmethod
    async def get_device_context(self) -> DeviceContext:
        """Return non-sensitive device display, power, connectivity, and service state."""

    @abstractmethod
    async def request_user_intervention(
        self,
        *,
        reason: str,
        instructions: str,
        timeout_ms: int = 120000,
        wait_for_completion: bool = True,
    ) -> UserInterventionResult:
        """Prompt the user on-device to complete a manual step (2FA, biometric, OTP, payment)."""
