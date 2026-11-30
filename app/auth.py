from __future__ import annotations

import secrets
import sqlite3
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Optional

import bcrypt
from fastapi import HTTPException, Request

from app.config import get_settings

DB_PATH = Path(__file__).resolve().parent.parent / "data" / "jarvis.db"


def _now() -> datetime:
    return datetime.now(timezone.utc)


def get_db() -> sqlite3.Connection:
    DB_PATH.parent.mkdir(parents=True, exist_ok=True)
    connection = sqlite3.connect(DB_PATH)
    connection.row_factory = sqlite3.Row
    connection.execute("PRAGMA foreign_keys = ON")
    return connection


def init_db() -> None:
    connection = get_db()
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS users (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            email TEXT UNIQUE NOT NULL,
            password_hash TEXT NOT NULL,
            role TEXT NOT NULL DEFAULT 'user',
            created_at TEXT NOT NULL,
            last_seen TEXT NOT NULL,
            is_online INTEGER NOT NULL DEFAULT 0
        )
        """
    )
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS sessions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            session_token TEXT UNIQUE NOT NULL,
            created_at TEXT NOT NULL,
            expires_at TEXT NOT NULL,
            FOREIGN KEY(user_id) REFERENCES users(id)
        )
        """
    )
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS conversations (
            id TEXT PRIMARY KEY,
            user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            title TEXT NOT NULL DEFAULT 'Nouvelle conversation',
            summary TEXT NOT NULL DEFAULT '',
            summarized_message_count INTEGER NOT NULL DEFAULT 0,
            metadata_json TEXT NOT NULL DEFAULT '{}',
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        )
        """
    )
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS conversation_messages (
            id TEXT PRIMARY KEY,
            conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
            role TEXT NOT NULL CHECK (role IN ('system', 'user', 'assistant', 'tool')),
            content TEXT NOT NULL,
            metadata_json TEXT NOT NULL DEFAULT '{}',
            created_at TEXT NOT NULL
        )
        """
    )
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS user_memories (
            id TEXT PRIMARY KEY,
            user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            source_conversation_id TEXT,
            content TEXT NOT NULL,
            normalized_content TEXT NOT NULL,
            created_at TEXT NOT NULL,
            UNIQUE (user_id, normalized_content)
        )
        """
    )
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS generated_images (
            id TEXT PRIMARY KEY,
            user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
            filename TEXT NOT NULL,
            prompt TEXT NOT NULL,
            model TEXT NOT NULL,
            elapsed_seconds REAL NOT NULL,
            created_at TEXT NOT NULL
        )
        """
    )
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS system_settings (
            setting_key TEXT PRIMARY KEY,
            setting_value TEXT NOT NULL,
            updated_at TEXT NOT NULL
        )
        """
    )
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS android_devices (
            device_id TEXT PRIMARY KEY,
            user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            device_name TEXT NOT NULL,
            battery_percent INTEGER,
            permissions_json TEXT NOT NULL DEFAULT '[]',
            enabled INTEGER NOT NULL DEFAULT 0,
            last_seen TEXT NOT NULL
        )
        """
    )
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS android_commands (
            id TEXT PRIMARY KEY,
            user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            device_id TEXT NOT NULL REFERENCES android_devices(device_id) ON DELETE CASCADE,
            action TEXT NOT NULL,
            parameters_json TEXT NOT NULL,
            requires_confirmation INTEGER NOT NULL DEFAULT 0,
            status TEXT NOT NULL DEFAULT 'pending'
                CHECK (status IN ('pending', 'dispatched', 'completed', 'failed', 'requires_confirmation')),
            result_json TEXT NOT NULL DEFAULT '{}',
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        )
        """
    )
    connection.execute(
        "CREATE INDEX IF NOT EXISTS idx_android_commands_pending "
        "ON android_commands(device_id, status, created_at)"
    )
    connection.execute("DROP TABLE IF EXISTS user_tool_preferences")
    connection.execute(
        """
        CREATE TABLE IF NOT EXISTS user_ai_preferences (
            user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
            provider TEXT NOT NULL DEFAULT 'ollama' CHECK (provider = 'ollama'),
            model TEXT NOT NULL DEFAULT 'qwen3:8b',
            updated_at TEXT NOT NULL
        )
        """
    )
    connection.execute(
        "CREATE INDEX IF NOT EXISTS idx_conversations_user_updated ON conversations(user_id, updated_at DESC)"
    )
    connection.execute(
        "CREATE INDEX IF NOT EXISTS idx_conversation_messages_order ON conversation_messages(conversation_id, created_at)"
    )
    connection.execute(
        "CREATE INDEX IF NOT EXISTS idx_user_memories_user_created ON user_memories(user_id, created_at DESC)"
    )
    connection.commit()
    connection.close()


def hash_password(password: str) -> str:
    salt = bcrypt.gensalt(rounds=12)
    return bcrypt.hashpw(password.encode("utf-8"), salt).decode("utf-8")


def verify_password(password: str, password_hash: str) -> bool:
    return bcrypt.checkpw(password.encode("utf-8"), password_hash.encode("utf-8"))


def email_is_valid(email: str) -> bool:
    if "@" not in email or "." not in email.split("@")[-1]:
        return False
    return True


def create_user(email: str, password: str, role: str | None = "user") -> dict[str, Any]:
    normalized_email = email.strip().lower()
    if not normalized_email or not email_is_valid(normalized_email):
        raise ValueError("Enter a valid email address.")
    if len(password) < 8:
        raise ValueError("Password must be at least 8 characters long.")

    password_hash = hash_password(password)
    connection = get_db()
    connection.execute("BEGIN IMMEDIATE")
    existing = connection.execute("SELECT id FROM users WHERE email = ?", (normalized_email,)).fetchone()
    if existing:
        connection.close()
        raise ValueError("An account already exists with this email.")

    assigned_role = role
    if assigned_role is None:
        user_count = connection.execute("SELECT COUNT(*) FROM users").fetchone()[0]
        if user_count and not get_settings().allow_registration:
            connection.close()
            raise ValueError("La création de comptes est désactivée.")
        assigned_role = "admin" if user_count == 0 else "user"

    now = _now().isoformat()
    user = connection.execute(
        """
        INSERT INTO users (email, password_hash, role, created_at, last_seen, is_online)
        VALUES (?, ?, ?, ?, ?, 1)
        """,
        (normalized_email, password_hash, assigned_role, now, now),
    )
    connection.commit()
    user_id = user.lastrowid
    connection.close()
    return {"id": user_id, "email": normalized_email, "role": assigned_role}


def get_user_by_email(email: str) -> Optional[sqlite3.Row]:
    connection = get_db()
    row = connection.execute("SELECT * FROM users WHERE email = ?", (email.strip().lower(),)).fetchone()
    connection.close()
    return row


def get_user_by_id(user_id: int) -> Optional[sqlite3.Row]:
    connection = get_db()
    row = connection.execute("SELECT * FROM users WHERE id = ?", (user_id,)).fetchone()
    connection.close()
    return row


def get_ai_preferences(user_id: int) -> dict[str, str]:
    connection = get_db()
    row = connection.execute(
        "SELECT provider, model FROM user_ai_preferences WHERE user_id = ?",
        (user_id,),
    ).fetchone()
    connection.close()
    if row is None:
        return {"provider": "ollama", "model": "auto"}
    return {"provider": row["provider"], "model": row["model"]}


def set_ai_preferences(user_id: int, provider: str, model: str) -> None:
    connection = get_db()
    connection.execute(
        """
        INSERT INTO user_ai_preferences (user_id, provider, model, updated_at)
        VALUES (?, ?, ?, ?)
        ON CONFLICT(user_id) DO UPDATE SET
            provider = excluded.provider,
            model = excluded.model,
            updated_at = excluded.updated_at
        """,
        (user_id, provider, model, _now().isoformat()),
    )
    connection.commit()
    connection.close()


def mark_user_active(user_id: int) -> None:
    connection = get_db()
    connection.execute(
        "UPDATE users SET last_seen = ?, is_online = 1 WHERE id = ?",
        (_now().isoformat(), user_id),
    )
    connection.commit()
    connection.close()


def mark_user_offline_if_no_sessions(user_id: int) -> None:
    connection = get_db()
    active_session = connection.execute(
        "SELECT 1 FROM sessions WHERE user_id = ? AND expires_at > ? LIMIT 1",
        (user_id, _now().isoformat()),
    ).fetchone()
    if active_session is None:
        connection.execute("UPDATE users SET is_online = 0 WHERE id = ?", (user_id,))
        connection.commit()
    connection.close()


def mark_user_offline_if_needed(user_id: int) -> None:
    connection = get_db()
    connection.execute(
        "UPDATE users SET is_online = 0 WHERE id = ? AND last_seen < ?",
        (user_id, (_now() - timedelta(minutes=5)).isoformat()),
    )
    connection.commit()
    connection.close()


def list_users_for_admin() -> list[dict[str, Any]]:
    connection = get_db()
    rows = connection.execute(
        """
        SELECT u.id, u.email, u.role, u.created_at, u.last_seen, u.is_online,
            (SELECT COUNT(*) FROM conversations c WHERE c.user_id = u.id) AS conversation_count,
            (
                SELECT COUNT(*)
                FROM conversations c
                JOIN conversation_messages m ON m.conversation_id = c.id
                WHERE c.user_id = u.id AND m.role IN ('user', 'assistant')
            ) AS message_count
        FROM users u
        ORDER BY u.created_at ASC, u.id ASC
        """
    ).fetchall()
    connection.close()

    online_cutoff = _now() - timedelta(minutes=5)
    users = []
    for row in rows:
        try:
            last_seen = datetime.fromisoformat(row["last_seen"])
            is_online = bool(row["is_online"]) and last_seen >= online_cutoff
        except (TypeError, ValueError):
            is_online = False
        users.append({
            "id": row["id"],
            "email": row["email"],
            "role": row["role"],
            "created_at": row["created_at"],
            "last_seen": row["last_seen"],
            "is_online": is_online,
            "conversation_count": row["conversation_count"],
            "message_count": row["message_count"],
        })
    return users


def update_user_role(user_id: int, role: str, acting_admin_id: int) -> None:
    if role not in {"admin", "user"}:
        raise ValueError("Le rôle doit être administrateur ou utilisateur.")
    if user_id == acting_admin_id:
        raise ValueError("Vous ne pouvez pas modifier vos propres permissions.")

    connection = get_db()
    connection.execute("BEGIN IMMEDIATE")
    target = connection.execute(
        "SELECT role FROM users WHERE id = ?", (user_id,)
    ).fetchone()
    if target is None:
        connection.rollback()
        connection.close()
        raise ValueError("Ce compte n’existe plus.")
    if target["role"] == "admin" and role != "admin":
        admin_count = connection.execute(
            "SELECT COUNT(*) FROM users WHERE role = 'admin'"
        ).fetchone()[0]
        if admin_count <= 1:
            connection.rollback()
            connection.close()
            raise ValueError("Le dernier administrateur ne peut pas être rétrogradé.")

    connection.execute("UPDATE users SET role = ? WHERE id = ?", (role, user_id))
    connection.commit()
    connection.close()


def delete_user_account(user_id: int, acting_admin_id: int) -> None:
    if user_id == acting_admin_id:
        raise ValueError("Vous ne pouvez pas supprimer votre propre compte.")

    connection = get_db()
    connection.execute("BEGIN IMMEDIATE")
    target = connection.execute(
        "SELECT role FROM users WHERE id = ?", (user_id,)
    ).fetchone()
    if target is None:
        connection.rollback()
        connection.close()
        raise ValueError("Ce compte n’existe plus.")
    if target["role"] == "admin":
        admin_count = connection.execute(
            "SELECT COUNT(*) FROM users WHERE role = 'admin'"
        ).fetchone()[0]
        if admin_count <= 1:
            connection.rollback()
            connection.close()
            raise ValueError("Le dernier administrateur ne peut pas être supprimé.")

    connection.execute("DELETE FROM sessions WHERE user_id = ?", (user_id,))
    connection.execute("DELETE FROM users WHERE id = ?", (user_id,))
    connection.commit()
    connection.close()


def authenticate_user(email: str, password: str) -> Optional[dict[str, Any]]:
    user = get_user_by_email(email)
    if not user:
        return None
    if not verify_password(password, user["password_hash"]):
        return None
    mark_user_active(user["id"])
    return {"id": user["id"], "email": user["email"], "role": user["role"]}


def make_session(user_id: int) -> str:
    token = secrets.token_urlsafe(32)
    now = _now()
    expires_at = (now + timedelta(days=7)).isoformat()
    connection = get_db()
    connection.execute(
        "INSERT INTO sessions (user_id, session_token, created_at, expires_at) VALUES (?, ?, ?, ?)",
        (user_id, token, now.isoformat(), expires_at),
    )
    connection.commit()
    connection.close()
    return token


def delete_session_for_request(request: Request) -> None:
    token = request.cookies.get("jarvis_session")
    if not token:
        return
    connection = get_db()
    connection.execute("DELETE FROM sessions WHERE session_token = ?", (token,))
    connection.commit()
    connection.close()


def get_current_user(request: Request) -> Optional[dict[str, Any]]:
    token = request.cookies.get("jarvis_session")
    if not token:
        return None

    connection = get_db()
    row = connection.execute(
        "SELECT s.user_id, s.expires_at, u.email, u.role, u.id FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.session_token = ?",
        (token,),
    ).fetchone()
    connection.close()
    if not row:
        return None

    expires_at = row["expires_at"]
    try:
        expires_dt = datetime.fromisoformat(expires_at)
    except ValueError:
        return None
    if expires_dt <= _now():
        connection = get_db()
        connection.execute("DELETE FROM sessions WHERE session_token = ?", (token,))
        connection.commit()
        connection.close()
        return None

    mark_user_active(row["id"])
    return {"id": row["id"], "email": row["email"], "role": row["role"]}


def require_auth(request: Request) -> dict[str, Any]:
    user = get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Authentication required.")
    return user


def require_admin(request: Request) -> dict[str, Any]:
    user = require_auth(request)
    if user.get("role") != "admin":
        raise HTTPException(status_code=403, detail="Admin access required.")
    return user


