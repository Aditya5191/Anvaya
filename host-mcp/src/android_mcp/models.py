"""Shared Pydantic models for Android MCP tools and bridge contracts."""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any, Literal
from pydantic import BaseModel, Field


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


class AppInfo(BaseModel):
    package_name: str
    app_name: str
    launchable: bool = True
    enabled: bool = True
    is_system: bool = False
    version_name: str | None = None
    main_activity: str | None = None
    categories: list[str] = Field(default_factory=list)
    aliases: list[str] = Field(default_factory=list)


class AppMatch(BaseModel):
    app: AppInfo
    score: float
    matched_by: str


class ForegroundAppInfo(BaseModel):
    package_name: str | None = None
    activity_name: str | None = None
    window_title: str | None = None
    source: Literal["accessibility", "usage_stats", "mock"] = "accessibility"
    observed_at: str = Field(default_factory=utc_now_iso)


class ActionDispatchResult(BaseModel):
    ok: bool
    message: str
    package_name: str | None = None
    activity_name: str | None = None
    details: dict[str, Any] = Field(default_factory=dict)


class PolicyDecision(BaseModel):
    allowed: bool
    reason: str = "ok"
    requires_intervention: bool = False
    matched_rule: str | None = None


class TaskSession(BaseModel):
    task_id: str
    goal: str
    permissions: list[str] = Field(default_factory=list)
    allowed_packages: list[str] = Field(default_factory=list)
    status: Literal["active", "paused", "completed", "cancelled", "failed"] = "active"
    is_default_session: bool = False
    created_at: str = Field(default_factory=utc_now_iso)


class BoundsRect(BaseModel):
    left: int
    top: int
    right: int
    bottom: int

    @property
    def width(self) -> int:
        return max(0, self.right - self.left)

    @property
    def height(self) -> int:
        return max(0, self.bottom - self.top)

    @property
    def center_x(self) -> int:
        return (self.left + self.right) // 2

    @property
    def center_y(self) -> int:
        return (self.top + self.bottom) // 2


class UiActionInfo(BaseModel):
    id: int
    name: str
    label: str | None = None
    arguments: list[str] = Field(default_factory=list)


class UiNode(BaseModel):
    element_id: str
    class_name: str | None = None
    package_name: str | None = None
    resource_id: str | None = None
    text: str | None = None
    content_description: str | None = None
    hint_text: str | None = None
    state_description: str | None = None
    bounds: BoundsRect | None = None
    clickable: bool = False
    long_clickable: bool = False
    editable: bool = False
    scrollable: bool = False
    checkable: bool = False
    checked: bool = False
    focusable: bool = False
    focused: bool = False
    selected: bool = False
    enabled: bool = True
    visible: bool = True
    is_password: bool = False
    actions: list[str] = Field(default_factory=list)
    structural_path: str = "0"
    children: list["UiNode"] = Field(default_factory=list)


UiNode.model_rebuild()


class UiTreeSnapshot(BaseModel):
    snapshot_id: str
    package_name: str | None = None
    activity_name: str | None = None
    window_id: int | None = None
    window_title: str | None = None
    blocked_by_policy: bool = False
    node_count: int = 0
    captured_at: str = Field(default_factory=utc_now_iso)
    root: UiNode | None = None


class WindowMetadata(BaseModel):
    window_id: int
    title: str | None = None
    package_name: str | None = None
    window_type: str = "application"
    layer: int = 0
    active: bool = False
    focused: bool = False
    bounds: BoundsRect | None = None


class WindowInfoResult(BaseModel):
    active_window: WindowMetadata | None = None
    windows: list[WindowMetadata] = Field(default_factory=list)


class ElementDetailsResult(BaseModel):
    snapshot_id: str
    element: UiNode
    parent: UiNode | None = None
    children: list[UiNode] = Field(default_factory=list)
    available_actions: list[UiActionInfo] = Field(default_factory=list)


class FocusedElementResult(BaseModel):
    snapshot_id: str
    focused_element: UiNode | None = None
    focus_type: Literal["input", "accessibility", "none"] = "none"


class UiDiffChange(BaseModel):
    key: str
    element_id: str | None = None
    class_name: str | None = None
    resource_id: str | None = None
    before: dict[str, Any] = Field(default_factory=dict)
    after: dict[str, Any] = Field(default_factory=dict)


class UiDiffResult(BaseModel):
    from_snapshot_id: str
    to_snapshot_id: str
    window_changed: bool = False
    from_package: str | None = None
    to_package: str | None = None
    added: list[UiNode] = Field(default_factory=list)
    removed: list[UiNode] = Field(default_factory=list)
    modified: list[UiDiffChange] = Field(default_factory=list)
    summary: str = ""


class TouchActionResult(BaseModel):
    ok: bool
    action: str
    message: str
    dispatched: bool = True
    action_id: str | None = None
    snapshot_id: str | None = None
    element_id: str | None = None
    resolved_element_id: str | None = None
    package_name: str | None = None
    details: dict[str, Any] = Field(default_factory=dict)


class UiEvent(BaseModel):
    seq: int
    event_type: str
    raw_type: int = 0
    package_name: str | None = None
    class_name: str | None = None
    text: str | None = None
    content_description: str | None = None
    timestamp: str = Field(default_factory=utc_now_iso)


class UiEventsBatch(BaseModel):
    latest_seq: int
    events: list[UiEvent] = Field(default_factory=list)


class NotificationEvent(BaseModel):
    seq: int
    key: str
    package_name: str
    app_name: str | None = None
    title: str | None = None
    text: str | None = None
    sub_text: str | None = None
    status: str = "posted"
    ongoing: bool = False
    has_reply_action: bool = False
    actions: list[str] = Field(default_factory=list)
    posted_at: str = Field(default_factory=utc_now_iso)


class NotificationEventsBatch(BaseModel):
    latest_seq: int
    listener_enabled: bool = True
    events: list[NotificationEvent] = Field(default_factory=list)


class ActionObservationResult(BaseModel):
    ok: bool
    action_id: str
    action: str
    dispatched: bool
    message: str
    pre_package: str | None = None
    post_package: str | None = None
    pre_seq: int = 0
    post_seq: int = 0
    ui_changed: bool = False
    observed_events: list[UiEvent] = Field(default_factory=list)


class VerifyUiConditionResult(BaseModel):
    ok: bool = True
    passed: bool
    snapshot_id: str
    active_package: str | None = None
    checks: list[str] = Field(default_factory=list)
    reason: str | None = None


class ContactMatch(BaseModel):
    contact_id: str
    display_name: str
    nickname: str | None = None
    phone_numbers: list[str] = Field(default_factory=list)
    emails: list[str] = Field(default_factory=list)


class CalendarEvent(BaseModel):
    event_id: int
    calendar_id: int
    title: str
    description: str | None = None
    location: str | None = None
    start_iso: str
    end_iso: str
    all_day: bool = False


class DocumentInfo(BaseModel):
    uri: str
    display_name: str | None = None
    mime_type: str | None = None
    size_bytes: int | None = None


class PickDocumentResult(BaseModel):
    ok: bool
    cancelled: bool = False
    message: str
    documents: list[DocumentInfo] = Field(default_factory=list)


class GestureStroke(BaseModel):
    points: list[list[int]]
    start_time_ms: int = 0
    duration_ms: int = 300


class ShortcutRoute(BaseModel):
    package_name: str
    app_name: str | None = None
    kind: str
    id: str | None = None
    label: str
    action: str | None = None
    activity_name: str | None = None
    schemes: list[str] = Field(default_factory=list)


class DeviceContext(BaseModel):
    sdk_int: int
    android_release: str
    manufacturer: str
    model: str
    screen_width_px: int
    screen_height_px: int
    density_dpi: int
    orientation: str
    screen_interactive: bool
    device_locked: bool
    battery_percent: int
    is_charging: bool
    network_transport: str
    accessibility_enabled: bool
    notification_listener_enabled: bool


class UserInterventionResult(BaseModel):
    ok: bool
    status: str
    completed: bool
    message: str


class WorkflowStep(BaseModel):
    action_type: str
    params: dict[str, Any] = Field(default_factory=dict)
    precondition: dict[str, Any] | None = None
    postcondition: dict[str, Any] | None = None
    stop_on_failure: bool = True


class SavedWorkflow(BaseModel):
    name: str
    description: str = ""
    steps: list[WorkflowStep] = Field(default_factory=list)
