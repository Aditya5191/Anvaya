"""Dual Policy Engine for package, intent, capability, and trace sanitization."""

from __future__ import annotations

import re
from urllib.parse import urlparse
from android_mcp.models import PolicyDecision, TaskSession


DEFAULT_BLOCKED_PACKAGES: frozenset[str] = frozenset(
    {
        "com.agilebits.onepassword",
        "com.x8bit.bitwarden",
        "com.lastpass.lpandroid",
        "keepass2android.keepass2android",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.duosecurity.duomobile",
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
    }
)

DEFAULT_ALLOWED_DEEP_LINK_SCHEMES: frozenset[str] = frozenset(
    {
        "https",
        "http",
        "tel",
        "mailto",
        "geo",
        "smsto",
        "sms",
        "market",
        "whatsapp",
        "tg",
        "slack",
        "spotify",
        "youtube",
        "intent",
    }
)

BLOCKED_URI_SCHEMES: frozenset[str] = frozenset({"file", "javascript", "data"})

SENSITIVE_KEY_RE = re.compile(
    r"(password|passwd|secret|token|pin|otp|cvv|ssn|auth|bearer)", re.IGNORECASE
)


class PolicyEngine:
    """Enforces host-side policy rules and sanitizes sensitive trace payloads."""

    def __init__(
        self,
        *,
        strict_task_mode: bool = False,
        allow_silent_mutations: bool = False,
        blocked_packages: set[str] | None = None,
        allowed_deep_link_schemes: set[str] | None = None,
    ) -> None:
        self.strict_task_mode = strict_task_mode
        self.allow_silent_mutations = allow_silent_mutations
        self.blocked_packages: set[str] = set(DEFAULT_BLOCKED_PACKAGES)
        if blocked_packages:
            self.blocked_packages.update(blocked_packages)
        self.allowed_deep_link_schemes: set[str] = set(DEFAULT_ALLOWED_DEEP_LINK_SCHEMES)
        if allowed_deep_link_schemes:
            self.allowed_deep_link_schemes.update(allowed_deep_link_schemes)
        self._active_task: TaskSession | None = None

    def set_active_task(self, task: TaskSession | None) -> None:
        self._active_task = task

    @property
    def active_task(self) -> TaskSession | None:
        return self._active_task

    def check_capability(
        self, capability: str, *, mutating: bool = False
    ) -> PolicyDecision:
        if not self.strict_task_mode or not mutating:
            return PolicyDecision(allowed=True)
        task = self._active_task
        if task is None or task.is_default_session or task.status != "active":
            return PolicyDecision(
                allowed=False,
                reason=(
                    f"Strict task mode is enabled: call start_task with capability "
                    f"'{capability}' before invoking mutating tool."
                ),
                matched_rule="strict_task_mode",
            )
        if task.permissions and capability not in task.permissions and "*" not in task.permissions:
            return PolicyDecision(
                allowed=False,
                reason=f"Active task '{task.task_id}' does not permit capability '{capability}'.",
                matched_rule="task_capability_scope",
            )
        return PolicyDecision(allowed=True)

    def check_package(
        self, package_name: str, *, capability: str = "app_launch"
    ) -> PolicyDecision:
        pkg = package_name.strip()
        if not pkg or "." not in pkg:
            return PolicyDecision(
                allowed=False,
                reason=f"Invalid Android package identifier: '{package_name}'.",
                matched_rule="invalid_package_format",
            )
        if pkg in self.blocked_packages:
            return PolicyDecision(
                allowed=False,
                reason=f"Package '{pkg}' is protected/blocked by policy.",
                requires_intervention=True,
                matched_rule="blocked_package",
            )
        cap_decision = self.check_capability(capability, mutating=True)
        if not cap_decision.allowed:
            return cap_decision
        task = self._active_task
        if (
            task is not None
            and not task.is_default_session
            and task.allowed_packages
            and pkg not in task.allowed_packages
            and "*" not in task.allowed_packages
        ):
            return PolicyDecision(
                allowed=False,
                reason=f"Package '{pkg}' is outside active task allowed_packages scope.",
                matched_rule="task_package_scope",
            )
        return PolicyDecision(allowed=True)

    def check_deep_link(self, uri: str, package_name: str | None = None) -> PolicyDecision:
        raw = uri.strip()
        if not raw:
            return PolicyDecision(
                allowed=False,
                reason="Deep link URI cannot be empty.",
                matched_rule="empty_uri",
            )
        parsed = urlparse(raw)
        scheme = parsed.scheme.lower()
        if not scheme:
            return PolicyDecision(
                allowed=False,
                reason=f"Deep link '{raw}' must include a valid URI scheme.",
                matched_rule="missing_scheme",
            )
        if scheme in BLOCKED_URI_SCHEMES:
            return PolicyDecision(
                allowed=False,
                reason=f"URI scheme '{scheme}' is blocked for deep-link dispatch.",
                matched_rule="blocked_uri_scheme",
            )
        if scheme not in self.allowed_deep_link_schemes:
            return PolicyDecision(
                allowed=False,
                reason=f"URI scheme '{scheme}' is not in the allowed deep-link schemes.",
                matched_rule="unapproved_uri_scheme",
            )
        if package_name:
            return self.check_package(package_name, capability="deep_link")
        return self.check_capability("deep_link", mutating=True)

    def sanitize_payload(self, value: object) -> object:
        """Recursively redact sensitive keys in trace records."""
        if isinstance(value, dict):
            cleaned: dict[str, object] = {}
            for k, v in value.items():
                key_str = str(k)
                if SENSITIVE_KEY_RE.search(key_str):
                    cleaned[key_str] = "[REDACTED]"
                else:
                    cleaned[key_str] = self.sanitize_payload(v)
            return cleaned
        if isinstance(value, list):
            return [self.sanitize_payload(item) for item in value]
        return value
