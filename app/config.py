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
    ollama_timeout_seconds: int = _get("OLLAMA_TIMEOUT_SECONDS", "600", int)
    text_model: str = _get("JARVIS_TEXT_MODEL", _get("OLLAMA_MODEL", "qwen3:8b"))
    code_model: str = _get("JARVIS_CODE_MODEL", "qwen2.5-coder:7b")
    vision_model: str = _get("JARVIS_VISION_MODEL", "qwen2.5vl:3b")
    router_model: str = _get("JARVIS_ROUTER_MODEL", _get("JARVIS_TEXT_MODEL", _get("OLLAMA_MODEL", "qwen3:8b")))
    android_model: str = _get("JARVIS_ANDROID_MODEL", "gemma3:4b")
    comfyui_url: str = _get("COMFYUI_URL", "http://127.0.0.1:8188")
    comfyui_directory: str = _get("COMFYUI_DIRECTORY", "")
    comfyui_python: str = _get("COMFYUI_PYTHON", "")
    comfyui_autostart: bool = _get("COMFYUI_AUTOSTART", "true").lower() == "true"
    comfyui_workflow: str = _get("COMFYUI_WORKFLOW", "")
    comfyui_timeout_seconds: int = _get("COMFYUI_TIMEOUT_SECONDS", "900", int)
    image_width: int = _get("JARVIS_IMAGE_WIDTH", "512", int)
    image_height: int = _get("JARVIS_IMAGE_HEIGHT", "512", int)
    image_steps: int = _get("JARVIS_IMAGE_STEPS", "20", int)
    image_checkpoint: str = _get("JARVIS_IMAGE_CHECKPOINT", "")
    temperature: float = _get("JARVIS_TEMPERATURE", "0.7", float)
    allow_registration: bool = _get("JARVIS_ALLOW_REGISTRATION", "false").lower() == "true"


_SETTINGS = Settings()


def get_settings() -> Settings:
    return _SETTINGS
