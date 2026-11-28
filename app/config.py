from __future__ import annotations

import os
from dataclasses import dataclass

from dotenv import load_dotenv

load_dotenv()


def _get(name: str, default: str, cast=None):
    value = os.getenv(name, default)
    if cast is None:
        return value
    return cast(value)


@dataclass
class Settings:
    version: str = "1.0.0"
    host: str = _get("JARVIS_HOST", "127.0.0.1")
    port: int = _get("JARVIS_PORT", "8000", int)
    environment: str = _get("JARVIS_ENV", "development")
    ollama_url: str = _get("OLLAMA_URL", "http://127.0.0.1:11434")
    ollama_model: str = _get("OLLAMA_MODEL", "qwen3:8b")
    temperature: float = _get("JARVIS_TEMPERATURE", "0.7", float)
    allow_registration: bool = _get("JARVIS_ALLOW_REGISTRATION", "false").lower() == "true"


_SETTINGS = Settings()


def get_settings() -> Settings:
    return _SETTINGS
