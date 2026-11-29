"""SQLite persistence for sanitized execution traces, task state, and saved workflows."""

from __future__ import annotations

import json
import sqlite3
from pathlib import Path
from typing import Any
from android_mcp.models import utc_now_iso


class TraceStore:
    """Thread-safe lightweight SQLite store for traces, tasks, and typed action recovery."""

    def __init__(self, db_path: Path) -> None:
        self.db_path = db_path
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._init_schema()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(self.db_path)
        conn.row_factory = sqlite3.Row
        return conn

    def _init_schema(self) -> None:
        with self._connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS execution_traces (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    task_id TEXT,
                    tool_name TEXT NOT NULL,
                    request_json TEXT NOT NULL,
                    response_json TEXT NOT NULL,
                    success INTEGER NOT NULL,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS tasks (
                    task_id TEXT PRIMARY KEY,
                    goal TEXT NOT NULL,
                    permissions_json TEXT NOT NULL,
                    allowed_packages_json TEXT NOT NULL,
                    status TEXT NOT NULL,
                    max_steps INTEGER NOT NULL,
                    steps_executed INTEGER NOT NULL DEFAULT 0,
                    checkpoint_json TEXT,
                    failure_reason TEXT,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS task_actions (
                    exec_id TEXT PRIMARY KEY,
                    task_id TEXT,
                    action_type TEXT NOT NULL,
                    params_json TEXT NOT NULL,
                    safe_to_retry INTEGER NOT NULL,
                    precondition_json TEXT,
                    postcondition_json TEXT,
                    result_json TEXT NOT NULL,
                    success INTEGER NOT NULL,
                    attempt_count INTEGER NOT NULL DEFAULT 1,
                    created_at TEXT NOT NULL
                );
                """
            )

    def record_trace(
        self,
        *,
        tool_name: str,
        request_payload: Any,
        response_payload: Any,
        success: bool,
        task_id: str | None = None,
    ) -> int:
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO execution_traces (
                    task_id, tool_name, request_json, response_json, success, created_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """,
                (
                    task_id,
                    tool_name,
                    json.dumps(request_payload, default=str),
                    json.dumps(response_payload, default=str),
                    1 if success else 0,
                    utc_now_iso(),
                ),
            )
            return int(cur.lastrowid or 0)

    def list_traces(
        self,
        *,
        task_id: str | None = None,
        tool_name: str | None = None,
        limit: int = 50,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if task_id:
            clauses.append("task_id = ?")
            params.append(task_id)
        if tool_name:
            clauses.append("tool_name = ?")
            params.append(tool_name)
        where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(max(1, limit))

        with self._connect() as conn:
            rows = conn.execute(
                f"""
                SELECT id, task_id, tool_name, request_json, response_json, success, created_at
                FROM execution_traces
                {where_sql}
                ORDER BY id DESC
                LIMIT ?
                """,
                tuple(params),
            ).fetchall()
        return [
            {
                "id": row["id"],
                "task_id": row["task_id"],
                "tool_name": row["tool_name"],
                "request": json.loads(row["request_json"]),
                "response": json.loads(row["response_json"]),
                "success": bool(row["success"]),
                "created_at": row["created_at"],
            }
            for row in reversed(rows)
        ]

    # --- Set 6: Tasks & action recovery ---

    def save_task(
        self,
        *,
        task_id: str,
        goal: str,
        permissions: list[str],
        allowed_packages: list[str],
        status: str = "active",
        max_steps: int = 50,
    ) -> dict[str, Any]:
        now = utc_now_iso()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO tasks (
                    task_id, goal, permissions_json, allowed_packages_json,
                    status, max_steps, steps_executed, checkpoint_json,
                    failure_reason, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, 0, NULL, NULL, ?, ?)
                """,
                (
                    task_id,
                    goal,
                    json.dumps(permissions),
                    json.dumps(allowed_packages),
                    status,
                    max_steps,
                    now,
                    now,
                ),
            )
        return self.get_task(task_id)  # type: ignore[return-value]

    def get_task(self, task_id: str) -> dict[str, Any] | None:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM tasks WHERE task_id = ?", (task_id,)).fetchone()
        if row is None:
            return None
        return {
            "task_id": row["task_id"],
            "goal": row["goal"],
            "permissions": json.loads(row["permissions_json"]),
            "allowed_packages": json.loads(row["allowed_packages_json"]),
            "status": row["status"],
            "max_steps": row["max_steps"],
            "steps_executed": row["steps_executed"],
            "checkpoint": json.loads(row["checkpoint_json"]) if row["checkpoint_json"] else None,
            "failure_reason": row["failure_reason"],
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
        }

    def update_task_state(
        self,
        task_id: str,
        *,
        status: str | None = None,
        steps_executed: int | None = None,
        checkpoint: dict[str, Any] | None = None,
        failure_reason: str | None = None,
    ) -> dict[str, Any] | None:
        existing = self.get_task(task_id)
        if existing is None:
            return None
        new_status = status if status is not None else existing["status"]
        new_steps = steps_executed if steps_executed is not None else existing["steps_executed"]
        new_cp = checkpoint if checkpoint is not None else existing["checkpoint"]
        new_fail = failure_reason if failure_reason is not None else existing["failure_reason"]
        with self._connect() as conn:
            conn.execute(
                """
                UPDATE tasks
                SET status = ?, steps_executed = ?, checkpoint_json = ?, failure_reason = ?, updated_at = ?
                WHERE task_id = ?
                """,
                (
                    new_status,
                    new_steps,
                    json.dumps(new_cp) if new_cp is not None else None,
                    new_fail,
                    utc_now_iso(),
                    task_id,
                ),
            )
        return self.get_task(task_id)

    def record_task_action(
        self,
        *,
        exec_id: str,
        task_id: str | None,
        action_type: str,
        params: dict[str, Any],
        safe_to_retry: bool,
        precondition: dict[str, Any] | None,
        postcondition: dict[str, Any] | None,
        result: dict[str, Any],
        success: bool,
    ) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO task_actions (
                    exec_id, task_id, action_type, params_json, safe_to_retry,
                    precondition_json, postcondition_json, result_json, success,
                    attempt_count, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                """,
                (
                    exec_id,
                    task_id,
                    action_type,
                    json.dumps(params, default=str),
                    1 if safe_to_retry else 0,
                    json.dumps(precondition, default=str) if precondition else None,
                    json.dumps(postcondition, default=str) if postcondition else None,
                    json.dumps(result, default=str),
                    1 if success else 0,
                    utc_now_iso(),
                ),
            )

    def get_task_action(self, exec_id: str | None = None) -> dict[str, Any] | None:
        with self._connect() as conn:
            if exec_id:
                row = conn.execute("SELECT * FROM task_actions WHERE exec_id = ?", (exec_id,)).fetchone()
            else:
                row = conn.execute("SELECT * FROM task_actions ORDER BY rowid DESC LIMIT 1").fetchone()
        if row is None:
            return None
        return {
            "exec_id": row["exec_id"],
            "task_id": row["task_id"],
            "action_type": row["action_type"],
            "params": json.loads(row["params_json"]),
            "safe_to_retry": bool(row["safe_to_retry"]),
            "precondition": json.loads(row["precondition_json"]) if row["precondition_json"] else None,
            "postcondition": json.loads(row["postcondition_json"]) if row["postcondition_json"] else None,
            "result": json.loads(row["result_json"]),
            "success": bool(row["success"]),
            "attempt_count": row["attempt_count"],
            "created_at": row["created_at"],
        }

    def update_task_action_retry(
        self,
        exec_id: str,
        *,
        result: dict[str, Any],
        success: bool,
    ) -> dict[str, Any] | None:
        with self._connect() as conn:
            conn.execute(
                """
                UPDATE task_actions
                SET result_json = ?, success = ?, attempt_count = attempt_count + 1
                WHERE exec_id = ?
                """,
                (json.dumps(result, default=str), 1 if success else 0, exec_id),
            )
        return self.get_task_action(exec_id)
