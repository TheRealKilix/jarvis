from __future__ import annotations

import re
import uuid
from datetime import datetime, timezone
from typing import Any

from app.auth import get_db

_NEW_CONVERSATION_TITLE = "Nouvelle conversation"
_MEMORY_ASSERTION = re.compile(
    r"^(?:je\s+(?:m['’]appelle|suis|travaille\s+(?:sur|chez)|pr[eé]f[eè]re)|"
    r"mon\s+(?:pr[eé]nom|nom|projet(?:\s+principal)?)\s+(?:est|s'appelle)|"
    r"i\s+am|i['’]m|my\s+(?:name|project)\s+is|i\s+work\s+(?:on|at))\b",
    re.IGNORECASE,
)


def _now() -> str:
    return datetime.now(timezone.utc).isoformat()


def _dict(row) -> dict[str, Any] | None:
    return dict(row) if row else None


def create_conversation(user_id: int, title: str | None = None) -> dict[str, Any]:
    conversation_id = str(uuid.uuid4())
    now = _now()
    chosen_title = (title or _NEW_CONVERSATION_TITLE).strip()[:120] or _NEW_CONVERSATION_TITLE
    connection = get_db()
    connection.execute(
        "INSERT INTO conversations (id, user_id, title, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
        (conversation_id, user_id, chosen_title, now, now),
    )
    connection.commit()
    row = connection.execute("SELECT * FROM conversations WHERE id = ?", (conversation_id,)).fetchone()
    connection.close()
    return dict(row)


def list_conversations(user_id: int) -> list[dict[str, Any]]:
    connection = get_db()
    rows = connection.execute(
        "SELECT id, user_id, title, created_at, updated_at FROM conversations "
        "WHERE user_id = ? ORDER BY updated_at DESC, rowid DESC",
        (user_id,),
    ).fetchall()
    connection.close()
    return [dict(row) for row in rows]


def get_conversation(user_id: int, conversation_id: str) -> dict[str, Any] | None:
    connection = get_db()
    row = connection.execute(
        "SELECT * FROM conversations WHERE id = ? AND user_id = ?",
        (conversation_id, user_id),
    ).fetchone()
    connection.close()
    return _dict(row)


def get_messages(conversation_id: str) -> list[dict[str, Any]]:
    connection = get_db()
    rows = connection.execute(
        "SELECT id, conversation_id, role, content, metadata_json, created_at "
        "FROM conversation_messages WHERE conversation_id = ? ORDER BY rowid",
        (conversation_id,),
    ).fetchall()
    connection.close()
    return [dict(row) for row in rows]


def _remember_statement(connection, user_id: int, conversation_id: str, content: str) -> None:
    normalized = " ".join(content.split())
    normalized = re.split(r"(?<=[.!?])\s+", normalized, maxsplit=1)[0]
    if len(normalized) < 5 or len(normalized) > 500 or not _MEMORY_ASSERTION.match(normalized):
        return
    connection.execute(
        """
        INSERT OR IGNORE INTO user_memories
            (id, user_id, source_conversation_id, content, normalized_content, created_at)
        VALUES (?, ?, ?, ?, ?, ?)
        """,
        (str(uuid.uuid4()), user_id, conversation_id, normalized, normalized.casefold(), _now()),
    )


def _summarize_older_messages(connection, conversation_id: str) -> None:
    conversation = connection.execute(
        "SELECT summary, summarized_message_count FROM conversations WHERE id = ?",
        (conversation_id,),
    ).fetchone()
    rows = connection.execute(
        "SELECT role, content FROM conversation_messages WHERE conversation_id = ? ORDER BY rowid",
        (conversation_id,),
    ).fetchall()
    summary_count = int(conversation["summarized_message_count"])
    cutoff = max(0, len(rows) - 16)
    if cutoff <= summary_count or len(rows) <= 20:
        return

    additions = []
    for row in rows[summary_count:cutoff]:
        text = " ".join(row["content"].split())
        if len(text) > 240:
            text = text[:237] + "..."
        additions.append(f"{row['role']}: {text}")
    summary = "\n".join(part for part in (conversation["summary"], *additions) if part)
    connection.execute(
        "UPDATE conversations SET summary = ?, summarized_message_count = ? WHERE id = ?",
        (summary, cutoff, conversation_id),
    )


def add_message(
    user_id: int,
    conversation_id: str,
    role: str,
    content: str,
    metadata_json: str = "{}",
) -> dict[str, Any] | None:
    now = _now()
    message_id = str(uuid.uuid4())
    connection = get_db()
    conversation = connection.execute(
        "SELECT id, title FROM conversations WHERE id = ? AND user_id = ?",
        (conversation_id, user_id),
    ).fetchone()
    if not conversation:
        connection.close()
        return None

    connection.execute(
        """
        INSERT INTO conversation_messages (id, conversation_id, role, content, metadata_json, created_at)
        VALUES (?, ?, ?, ?, ?, ?)
        """,
        (message_id, conversation_id, role, content, metadata_json, now),
    )
    if role == "user":
        if conversation["title"] == _NEW_CONVERSATION_TITLE:
            title = " ".join(content.split())[:64].strip(" .!?\t\r\n") or _NEW_CONVERSATION_TITLE
            connection.execute("UPDATE conversations SET title = ? WHERE id = ?", (title, conversation_id))
        _remember_statement(connection, user_id, conversation_id, content)
    connection.execute("UPDATE conversations SET updated_at = ? WHERE id = ?", (now, conversation_id))
    _summarize_older_messages(connection, conversation_id)
    connection.commit()
    row = connection.execute(
        "SELECT id, conversation_id, role, content, metadata_json, created_at "
        "FROM conversation_messages WHERE id = ?",
        (message_id,),
    ).fetchone()
    connection.close()
    return dict(row)


def get_context(user_id: int, conversation_id: str) -> dict[str, Any] | None:
    connection = get_db()
    conversation = connection.execute(
        "SELECT * FROM conversations WHERE id = ? AND user_id = ?",
        (conversation_id, user_id),
    ).fetchone()
    if not conversation:
        connection.close()
        return None
    rows = connection.execute(
        "SELECT role, content FROM conversation_messages WHERE conversation_id = ? ORDER BY rowid",
        (conversation_id,),
    ).fetchall()
    memories = connection.execute(
        "SELECT content FROM user_memories WHERE user_id = ? ORDER BY created_at DESC LIMIT 16",
        (user_id,),
    ).fetchall()
    result = {
        "summary": conversation["summary"],
        "history": [dict(row) for row in rows[int(conversation["summarized_message_count"]):]],
        "memories": [row["content"] for row in memories],
    }
    connection.close()
    return result


def rename_conversation(user_id: int, conversation_id: str, title: str) -> dict[str, Any] | None:
    chosen_title = " ".join(title.split())[:120]
    if not chosen_title:
        return None
    connection = get_db()
    connection.execute(
        "UPDATE conversations SET title = ?, updated_at = ? WHERE id = ? AND user_id = ?",
        (chosen_title, _now(), conversation_id, user_id),
    )
    connection.commit()
    row = connection.execute(
        "SELECT * FROM conversations WHERE id = ? AND user_id = ?",
        (conversation_id, user_id),
    ).fetchone()
    connection.close()
    return _dict(row)


def delete_conversation(user_id: int, conversation_id: str) -> bool:
    connection = get_db()
    cursor = connection.execute(
        "DELETE FROM conversations WHERE id = ? AND user_id = ?",
        (conversation_id, user_id),
    )
    connection.commit()
    connection.close()
    return cursor.rowcount > 0