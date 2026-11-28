import json

from app.ollama_http import OllamaClient


def test_lists_all_models_reported_by_ollama(monkeypatch):
    class Response:
        def raise_for_status(self):
            pass

        def json(self):
            return {
                "models": [
                    {"name": "qwen3:8b"},
                    {"name": "llama3.2:3b"},
                    {"name": "gemma3:latest"},
                ]
            }

    monkeypatch.setattr("app.ollama_http.requests.get", lambda *args, **kwargs: Response())

    assert OllamaClient("http://localhost:11434", "").list_models() == [
        "qwen3:8b",
        "llama3.2:3b",
        "gemma3:latest",
    ]


def test_chat_sends_only_standard_messages_without_tools(monkeypatch):
    captured = {}

    class Response:
        def raise_for_status(self):
            pass

        def iter_lines(self, chunk_size):
            yield json.dumps({"message": {"content": "Salut."}, "done": False}).encode()
            yield json.dumps({"done": True}).encode()

        def close(self):
            pass

    def fake_post(url, **kwargs):
        captured.update({"url": url, **kwargs})
        return Response()

    monkeypatch.setattr("app.ollama_http.requests.post", fake_post)
    client = OllamaClient("http://localhost:11434", "fallback")

    assert list(client.chat([{"role": "user", "content": "Salut"}], model="gemma3:latest", stream=True)) == [
        "Salut."
    ]
    assert captured["json"] == {
        "model": "gemma3:latest",
        "messages": [{"role": "user", "content": "Salut"}],
        "stream": True,
        "options": {"temperature": 0.7},
    }
