from types import SimpleNamespace

from fastapi.testclient import TestClient

from app import auth
from app.interfaces import chat_api


class FakeOllama:
    models = ["qwen3:8b", "llama3.2:3b", "gemma3:latest"]
    calls = []

    def __init__(self, base_url, default_model):
        pass

    def is_available(self):
        return True

    def list_models(self):
        return self.models

    def chat(self, messages, model=None, temperature=0.7, stream=False):
        self.calls.append({"messages": messages, "model": model, "stream": stream})
        return iter(["Réponse."]) if stream else "Réponse."


def create_client(monkeypatch, tmp_path):
    FakeOllama.calls = []
    monkeypatch.setattr(auth, "DB_PATH", tmp_path / "jarvis.db")
    monkeypatch.setattr(chat_api, "OllamaClient", FakeOllama)
    return TestClient(chat_api.create_app())


def register_and_login(client):
    response = client.post(
        "/api/register",
        json={"email": "user@example.com", "password": "un-mot-de-passe-solide"},
    )
    assert response.status_code == 200
    response = client.post(
        "/api/login",
        json={"email": "user@example.com", "password": "un-mot-de-passe-solide"},
    )
    assert response.status_code == 200


def test_health_identifies_current_ui_version(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)

    response = client.get("/api/health")

    assert response.status_code == 200
    assert response.json()["ui_version"] == "2026-11-27"


def test_chat_is_plain_and_supports_every_installed_model(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    models = client.get("/api/models").json()
    assert models["models"] == FakeOllama.models
    assert models["current"] in FakeOllama.models

    conversation = client.post("/api/conversations", json={}).json()
    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Bonjour", "model": "gemma3:latest"},
    )

    assert response.status_code == 200
    assert '"content": "Réponse."' in response.text
    assert FakeOllama.calls[0] == {
        "messages": [
            {"role": "system", "content": chat_api.SYSTEM_PROMPT},
            {"role": "user", "content": "Bonjour"},
        ],
        "model": "gemma3:latest",
        "stream": True,
    }
    assert "JARVIS" in FakeOllama.calls[0]["messages"][0]["content"]
    assert "ne peux ni exécuter des commandes" in FakeOllama.calls[0]["messages"][0]["content"]


def test_new_conversation_has_no_preset_messages(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    conversation = client.post("/api/conversations", json={}).json()

    assert client.get(f"/api/conversations/{conversation['id']}").json()["messages"] == []


def test_setup_status_closes_after_first_account(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)

    assert client.get("/api/me").json() == {
        "authenticated": False,
        "setup_required": True,
        "ui_version": "2026-11-27",
    }
    register_and_login(client)
    assert client.get("/api/me").json() == {
        "authenticated": True,
        "email": "user@example.com",
        "ui_version": "2026-11-27",
    }


def test_secure_cookie_supports_local_http_and_remote_https(monkeypatch, tmp_path):
    monkeypatch.setattr(
        chat_api,
        "get_settings",
        lambda: SimpleNamespace(
            version="1.0",
            ollama_url="http://localhost:11434",
            ollama_model="qwen3:8b",
            temperature=0.7,
        ),
    )
    client = create_client(monkeypatch, tmp_path)
    client.post(
        "/api/register",
        json={"email": "user@example.com", "password": "un-mot-de-passe-solide"},
    )

    local = client.post(
        "/api/login",
        json={"email": "user@example.com", "password": "un-mot-de-passe-solide"},
    )
    remote = client.post(
        "/api/login",
        json={"email": "user@example.com", "password": "un-mot-de-passe-solide"},
        headers={"x-forwarded-proto": "https"},
    )

    assert "secure" not in local.headers["set-cookie"].lower()
    assert "secure" in remote.headers["set-cookie"].lower()


def test_system_stats_are_available_only_after_login(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)

    assert client.get("/api/system/stats").status_code == 401
    register_and_login(client)
    stats = client.get("/api/system/stats")

    assert stats.status_code == 200
    assert {"cpu_percent", "ram_percent", "gpu_percent", "vram_total_gb"} <= set(stats.json())


def test_registration_closes_after_first_account(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    response = client.post(
        "/api/register",
        json={"email": "second@example.com", "password": "un-autre-mot-de-passe"},
    )

    assert response.status_code == 400
    assert response.json()["detail"] == "La création de comptes est désactivée."


def test_command_and_agent_routes_are_not_registered(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    assert client.get("/api/agents").status_code == 404
    assert client.get("/api/tool-permissions").status_code == 404
    assert client.post("/api/tool-approvals/request").status_code == 404


def test_home_page_is_a_plain_chat_without_suggestions(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)

    response = client.get("/")

    assert response.status_code == 200
    assert 'name="jarvis-ui-version" content="2026-11-27"' in response.text
    assert 'id="chat-form"' in response.text
    assert 'id="new-conversation"' in response.text
    assert 'aria-label="Ouvrir les conversations"' in response.text
    assert "thinking-indicator" in response.text
    assert "sidebar-collapsed" in response.text
    assert "conversation-rename-form" in response.text
    assert "window.prompt" not in response.text
    assert "function renderMarkdown" in response.text
    assert "function highlightCode" in response.text
    assert "copy-code" in response.text
    assert "tool-activity" not in response.text
    assert "suggestion" not in response.text.lower()
