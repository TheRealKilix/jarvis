from __future__ import annotations

import json
from collections.abc import Iterator

import requests


class OllamaClient:
    def __init__(self, base_url: str, default_model: str):
        self.base_url = base_url.rstrip("/")
        self.default_model = default_model

    def is_available(self) -> bool:
        try:
            response = requests.get(f"{self.base_url}/api/tags", timeout=5)
            response.raise_for_status()
            return True
        except requests.RequestException:
            return False

    def list_models(self) -> list[str]:
        response = requests.get(f"{self.base_url}/api/tags", timeout=10)
        response.raise_for_status()
        models = response.json().get("models", [])
        return [
            name
            for item in models
            if isinstance(item, dict) and isinstance((name := item.get("name")), str)
        ]

    def chat(
        self,
        messages: list[dict[str, str]],
        model: str | None = None,
        temperature: float = 0.7,
        stream: bool = False,
    ) -> str | Iterator[str]:
        chosen = (model or self.default_model).strip()
        if not chosen:
            raise ValueError("An Ollama model must be selected.")
        response = requests.post(
            f"{self.base_url}/api/chat",
            json={
                "model": chosen,
                "messages": messages,
                "stream": stream,
                "options": {"temperature": temperature},
            },
            timeout=120,
            stream=stream,
        )
        response.raise_for_status()
        if not stream:
            data = response.json()
            if data.get("error"):
                raise RuntimeError(str(data["error"]))
            return str(data.get("message", {}).get("content", ""))

        def iter_content() -> Iterator[str]:
            try:
                for line in response.iter_lines(chunk_size=1):
                    if not line:
                        continue
                    decoded = line.decode("utf-8", errors="replace") if isinstance(line, bytes) else str(line)
                    try:
                        payload = json.loads(decoded)
                    except json.JSONDecodeError:
                        continue
                    if payload.get("error"):
                        raise RuntimeError(str(payload["error"]))
                    message = payload.get("message", {})
                    content = message.get("content", "") if isinstance(message, dict) else ""
                    if content:
                        yield str(content)
                    if payload.get("done"):
                        break
            finally:
                response.close()

        return iter_content()
