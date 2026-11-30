import base64
import json
from types import SimpleNamespace

import requests
from fastapi.testclient import TestClient

from app import auth
from app.interfaces import chat_api


class FakeOllama:
    models = [
        "qwen3:8b",
        "gemma3:4b",
        "qwen2.5-coder:7b",
        "qwen2.5vl:3b",
        "llama3.2:3b",
        "gemma3:latest",
    ]
    calls = []

    def __init__(self, base_url, default_model, timeout_seconds=600):
        pass

    def is_available(self):
        return True

    def list_models(self):
        return self.models

    def unload_models_except(self, model):
        pass

    def unload_loaded_models(self):
        pass

    def chat(self, messages, model=None, temperature=0.7, stream=False, format=None):
        call = {"messages": messages, "model": model, "stream": stream}
        if format is not None:
            call["format"] = format
        self.calls.append(call)
        if format == "json":
            return json.dumps(
                {"action": "OPEN_APP", "parameters": {"app_name": "Spotify"}}
            )
        return iter(["Réponse."]) if stream else "Réponse."


class FakeComfyUI:
    def __init__(self, base_url, timeout_seconds):
        pass

    def status(self):
        return {
            "available": True,
            "device": "cuda:0 NVIDIA GeForce RTX 3060",
            "vram_free": 5 * 1024**3,
        }

    def release_models(self):
        pass

    def generate(self, settings, prompt, negative_prompt, cancel_event, on_progress, on_prompt_id):
        on_prompt_id("fake-prompt")
        on_progress(20, settings.image_steps, "Génération GPU")
        return base64.b64decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/lS8AAAAASUVORK5CYII="
        ), 0.2


def create_client(monkeypatch, tmp_path, ollama_cls=FakeOllama):
    FakeOllama.calls = []
    monkeypatch.setattr(auth, "DB_PATH", tmp_path / "jarvis.db")
    monkeypatch.setattr(chat_api, "OllamaClient", ollama_cls)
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
    assert response.json()["ui_version"] == "2026-11-30.4"


def test_admin_server_metrics_are_protected_and_include_host_telemetry(
    monkeypatch, tmp_path
):
    monkeypatch.setattr(
        auth, "get_settings", lambda: SimpleNamespace(allow_registration=True)
    )
    anonymous = create_client(monkeypatch, tmp_path)
    assert anonymous.get("/api/admin/server/metrics").status_code == 401

    admin = create_client(monkeypatch, tmp_path)
    register_and_login(admin)
    monkeypatch.setattr(
        chat_api.SystemStats,
        "fetch",
        staticmethod(lambda: {"cpu_percent": 37.5, "ram_percent": 62.0}),
    )
    monkeypatch.setattr(
        chat_api.SystemStats,
        "server_details",
        staticmethod(
            lambda: {
                "hostname": "jarvis-pc",
                "operating_system": "Windows 11",
                "cpu_logical_cores": 12,
                "uptime_seconds": 3600,
                "disk_percent": 45.0,
                "disk_used_gb": 180.0,
                "disk_total_gb": 400.0,
            }
        ),
    )

    response = admin.get("/api/admin/server/metrics")

    assert response.status_code == 200
    result = response.json()
    assert result["metrics"]["hostname"] == "jarvis-pc"
    assert result["metrics"]["cpu_percent"] == 37.5
    assert result["metrics"]["disk_total_gb"] == 400.0
    assert result["sampled_at"]

    second_user = create_client(monkeypatch, tmp_path)
    second_user.post(
        "/api/register",
        json={"email": "user2@example.com", "password": "un-mot-de-passe-solide"},
    )
    second_user.post(
        "/api/login",
        json={"email": "user2@example.com", "password": "un-mot-de-passe-solide"},
    )
    assert second_user.get("/api/admin/server/metrics").status_code == 403


def test_chat_is_plain_and_supports_every_installed_model(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    models = client.get("/api/models").json()
    assert models["models"] == FakeOllama.models
    assert models["current"] == "auto"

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
        "ui_version": "2026-11-30.4",
    }
    register_and_login(client)
    assert client.get("/api/me").json() == {
        "authenticated": True,
        "id": 1,
        "email": "user@example.com",
        "role": "admin",
        "ui_version": "2026-11-30.4",
    }


def test_logout_revokes_session_and_expires_cookie(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    response = client.post("/api/logout", json={})

    assert response.status_code == 200
    assert "jarvis_session" in response.headers["set-cookie"]
    assert client.get("/api/me").json()["authenticated"] is False


def test_logout_marks_user_offline_immediately(monkeypatch, tmp_path):
    monkeypatch.setattr(
        auth, "get_settings", lambda: SimpleNamespace(allow_registration=True)
    )
    admin = create_client(monkeypatch, tmp_path)
    register_and_login(admin)
    user = TestClient(admin.app)
    response = user.post(
        "/api/register",
        json={"email": "luna@example.com", "password": "un-mot-de-passe-solide"},
    )
    assert response.status_code == 200
    response = user.post(
        "/api/login",
        json={"email": "luna@example.com", "password": "un-mot-de-passe-solide"},
    )
    assert response.status_code == 200

    users = admin.get("/api/admin/users").json()["users"]
    luna = next(account for account in users if account["email"] == "luna@example.com")
    assert luna["is_online"] is True

    assert user.post("/api/logout", json={}).status_code == 200
    users = admin.get("/api/admin/users").json()["users"]
    luna = next(account for account in users if account["email"] == "luna@example.com")
    assert luna["is_online"] is False


def test_automatic_model_aliases_are_accepted(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    preference = client.put(
        "/api/ai-settings",
        json={"model": "Automatique · JARVIS choisit"},
    )
    assert preference.status_code == 200
    assert preference.json()["model"] == "auto"
    conversation = client.post("/api/conversations", json={}).json()
    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Bonjour", "model": "automatic"},
    )
    assert response.status_code == 200
    assert '"content": "Réponse."' in response.text

    stale_preference = client.put(
        "/api/ai-settings",
        json={"model": "qwen-model-removed-from-ollama"},
    )
    assert stale_preference.status_code == 200
    assert stale_preference.json()["model"] == "auto"
    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Réponds-moi", "model": "old-model-tag"},
    )
    assert response.status_code == 200
    assert '"content": "Réponse."' in response.text


def test_auto_router_selects_code_specialist_and_vision_model(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    code = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Peux-tu déboguer ce script Python ?", "model": "auto"},
    )
    assert code.status_code == 200
    assert '"specialist": "Programmation"' in code.text
    assert FakeOllama.calls[-1]["model"] == "qwen2.5-coder:7b"

    image = {
        "mime_type": "image/png",
        "data": "iVBORw0KGgo=",
    }
    vision = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Qu’y a-t-il sur cette image ?", "model": "auto", "images": [image]},
    )
    assert vision.status_code == 200
    assert '"specialist": "Vision"' in vision.text
    assert FakeOllama.calls[-1]["model"] == "qwen2.5vl:3b"
    assert FakeOllama.calls[-1]["messages"][-1]["images"] == [image["data"]]

    manual = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Décris cette image.", "model": "qwen2.5vl:3b", "images": [image]},
    )
    assert manual.status_code == 200
    assert '"specialist": "Manuel"' in manual.text
    assert FakeOllama.calls[-1]["model"] == "qwen2.5vl:3b"
    assert FakeOllama.calls[-1]["messages"][-1]["images"] == [image["data"]]
    assert any(
        "Ne prétends pas ne pas pouvoir voir les images." in item["content"]
        for item in FakeOllama.calls[-1]["messages"]
    )


def test_ollama_timeout_is_reported_instead_of_generic_routing_error(monkeypatch, tmp_path):
    class TimeoutOllama(FakeOllama):
        def chat(self, messages, model=None, temperature=0.7, stream=False):
            if stream:
                def timed_out():
                    raise requests.Timeout("read timed out")
                    yield ""

                return timed_out()
            return "not a classifier response"

    client = create_client(monkeypatch, tmp_path, ollama_cls=TimeoutOllama)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Réponds-moi", "model": "qwen3:8b"},
    )

    assert response.status_code == 200
    assert "Ollama n’a pas terminé sa réponse après 600 secondes" in response.text


def test_android_command_reports_offline_phone_without_calling_chat_model(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Lance Spotify", "model": "auto"},
    )

    assert response.status_code == 200
    assert "Aucun téléphone JARVIS connecté" in response.text
    assert FakeOllama.calls == []


def test_unsupported_close_apps_request_is_not_claimed_or_sent_to_phone(
    monkeypatch, tmp_path
):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Ferme toutes mes applications", "model": "auto"},
    )

    assert response.status_code == 200
    assert "n’autorise pas" in response.text
    assert "Aucun téléphone JARVIS connecté" not in response.text
    assert FakeOllama.calls == []


def test_weather_request_without_a_city_asks_for_location(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Donne-moi la météo du jour", "model": "auto"},
    )

    assert response.status_code == 200
    assert "Pour quelle ville" in response.text
    assert "[Insérer" not in response.text
    assert FakeOllama.calls == []


def test_weather_request_with_city_uses_verified_live_forecast(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()
    locations = []

    def forecast(location):
        locations.append(location)
        return "Demain à Lyon : ciel dégagé, 8 à 17 °C."

    monkeypatch.setattr(chat_api, "tomorrow_forecast", forecast)

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Météo de demain à Lyon s'il te plaît", "model": "auto"},
    )

    assert response.status_code == 200
    assert "Demain à Lyon" in response.text
    assert locations == ["Lyon"]
    assert FakeOllama.calls == []


def test_weather_request_can_collect_city_in_followup(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()
    location = []
    monkeypatch.setattr(
        chat_api,
        "tomorrow_forecast",
        lambda city: location.append(city) or "Demain à Lyon : ciel dégagé.",
    )

    prompt = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Météo de demain ?", "model": "auto"},
    )
    followup = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Lyon", "model": "auto"},
    )

    assert "Pour quelle ville" in prompt.text
    assert "Demain à Lyon" in followup.text
    assert location == ["Lyon"]


def test_unavailable_email_and_calendar_data_are_not_fabricated(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    for message in (
        "Le dernier message Outlook",
        "Consulte mon agenda cette semaine",
        "Supprime le message Proton que je viens de recevoir",
    ):
        response = client.post(
            f"/api/conversations/{conversation['id']}/messages",
            json={"message": message, "model": "auto"},
        )
        assert response.status_code == 200
        assert (
            "e-mails" in response.text
            or "e-mail" in response.text
            or "agenda" in response.text
            or "Aucun téléphone JARVIS connecté" in response.text
            or "Aucune action exécutée" in response.text
        )

    assert FakeOllama.calls == []


def test_unclassified_phone_intent_never_falls_back_to_freeform_chat(
    monkeypatch, tmp_path
):
    class InvalidActionModel(FakeOllama):
        def chat(self, messages, model=None, temperature=0.7, stream=False, format=None):
            self.calls.append({"messages": messages, "model": model, "stream": stream, "format": format})
            if format == "json":
                return '{"action":"SEND_EMAIL","parameters":{"address":"user@example.com"}}'
            raise AssertionError("Invalid phone actions must not be sent to chat.")

    client = create_client(monkeypatch, tmp_path, ollama_cls=InvalidActionModel)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Appelle", "model": "auto"},
    )

    assert response.status_code == 200
    assert "Aucune action exécutée" in response.text
    assert all(not call["stream"] for call in InvalidActionModel.calls)


def test_generated_message_is_drafted_before_phone_confirmation(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "envoie un message mignon à ma chérie", "model": "auto"},
    )

    assert response.status_code == 200
    assert "Aucun téléphone JARVIS connecté" in response.text
    assert "Brouillon proposé, non envoyé" in response.text
    assert "Réponse." in response.text
    assert not any(call["stream"] for call in FakeOllama.calls)


def test_email_is_drafted_but_never_claimed_sent_without_phone_confirmation(
    monkeypatch, tmp_path
):
    class EmailDraftOllama(FakeOllama):
        def chat(self, messages, model=None, temperature=0.7, stream=False, format=None):
            self.calls.append(
                {"messages": messages, "model": model, "stream": stream, "format": format}
            )
            if format == "json":
                return json.dumps(
                    {
                        "subject": "Absence à la réunion",
                        "body": "Je ne pourrai pas être présent demain à 10 h.",
                    }
                )
            return iter(["Réponse."]) if stream else "Réponse."

    client = create_client(monkeypatch, tmp_path, ollama_cls=EmailDraftOllama)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={
            "message": (
                "rédige un mail à Arroyas.andgel@outlook. fr qui explique que je ne "
                "pourrais pas être là à la réunion de 10h demain et envoie-le sur "
                "ma messagerie Outlook"
            ),
            "model": "auto",
        },
    )

    assert response.status_code == 200
    assert "Aucun téléphone JARVIS connecté" in response.text
    assert "Brouillon d’e-mail, non envoyé" in response.text
    assert "Absence à la réunion" in response.text
    assert "Je ne pourrai pas être présent demain à 10 h." in response.text
    assert not any(call["stream"] for call in EmailDraftOllama.calls)


def test_simple_music_query_skips_gemma_but_still_checks_phone_presence(
    monkeypatch, tmp_path
):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={
            "message": "Mets une musique calme avec Spotify sur mon téléphone",
            "model": "auto",
        },
    )

    assert response.status_code == 200
    assert "Aucun téléphone JARVIS connecté" in response.text
    assert FakeOllama.calls == []


def test_android_device_command_delivery_and_revocation(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    device_id = "12345678-1234-1234-1234-123456789abc"
    registration = client.put(
        f"/api/android/devices/{device_id}",
        json={
            "device_name": "Test phone",
            "battery_percent": 71,
            "permissions": ["POST_NOTIFICATIONS"],
            "enabled": True,
        },
    )
    assert registration.status_code == 200
    device = client.get("/api/android/devices").json()["devices"][0]
    assert device["connected"] is True
    assert device["battery_percent"] == 71

    command_id = "87654321-4321-4321-4321-cba987654321"
    now = "2026-11-29T20:00:00+00:00"
    connection = auth.get_db()
    connection.execute(
        """
        INSERT INTO android_commands
            (id, user_id, device_id, action, parameters_json, status, created_at, updated_at)
        VALUES (?, 1, ?, 'OPEN_APP', '{"app_name":"Spotify"}', 'pending', ?, ?)
        """,
        (command_id, device_id, now, now),
    )
    connection.commit()
    connection.close()

    delivered = client.get(
        f"/api/android/devices/{device_id}/commands/next?wait_seconds=0"
    ).json()["command"]
    assert delivered == {
        "id": command_id,
        "action": "OPEN_APP",
        "parameters": {"app_name": "Spotify"},
        "requires_confirmation": False,
    }
    result = client.post(
        f"/api/android/devices/{device_id}/commands/{command_id}/result",
        json={"status": "completed", "result": {"message": "Spotify ouvert."}},
    )
    assert result.status_code == 200

    revoked = client.delete(f"/api/android/devices/{device_id}")
    assert revoked.status_code == 200
    assert client.get("/api/android/devices").json()["devices"][0]["enabled"] is False


def test_admin_can_configure_specialists_and_safe_image_settings(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    mapping = client.put(
        "/api/model-settings",
        json={"specialists": {"general": "llama3.2:3b", "code": "qwen2.5-coder:7b"}},
    )
    assert mapping.status_code == 200
    assert mapping.json()["specialists"]["general"] == "llama3.2:3b"
    assert client.get("/api/image-settings").status_code == 200

    safe = client.put(
        "/api/image-settings",
        json={"image_width": 640, "image_height": 512, "image_steps": 18},
    )
    assert safe.status_code == 200
    assert safe.json()["settings"]["image_width"] == 640
    invalid = client.put("/api/image-settings", json={"image_width": 513})
    assert invalid.status_code == 400


def test_image_generation_stream_saves_and_serves_generated_image(monkeypatch, tmp_path):
    settings = SimpleNamespace(
        version="1.0",
        ollama_url="http://127.0.0.1:11434",
        ollama_model="qwen3:8b",
        text_model="qwen3:8b",
        code_model="qwen2.5-coder:7b",
        vision_model="qwen2.5vl:3b",
        router_model="qwen3:8b",
        comfyui_url="http://127.0.0.1:8188",
        comfyui_timeout_seconds=900,
        comfyui_workflow="",
        image_checkpoint="sd15.safetensors",
        image_width=512,
        image_height=512,
        image_steps=20,
        temperature=0.7,
    )
    monkeypatch.setattr(chat_api, "get_settings", lambda: settings)
    monkeypatch.setattr(chat_api, "ComfyUIClient", FakeComfyUI)
    monkeypatch.setattr(chat_api, "IMAGE_OUTPUT_DIR", tmp_path / "images")
    monkeypatch.setattr(
        chat_api.psutil,
        "virtual_memory",
        lambda: SimpleNamespace(available=2 * 1024**3),
    )
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Génère une image d’une banane.", "model": "auto"},
    )

    assert response.status_code == 200
    assert '"type": "image"' in response.text
    image_start = next(
        json.loads(line[6:])
        for line in response.text.splitlines()
        if line.startswith("data: ") and '"type": "image_start"' in line
    )
    generation_status = client.get(
        f"/api/image-generations/{image_start['generation_id']}"
    ).json()
    assert generation_status["status"] == "completed"
    generation = client.get(
        f"/api/conversations/{conversation['id']}/images"
    ).json()["images"][0]
    downloaded = client.get(generation["url"])
    assert downloaded.status_code == 200
    assert downloaded.headers["content-type"] == "image/png"
    saved_chat = client.get(f"/api/conversations/{conversation['id']}").json()
    assert saved_chat["messages"][-1]["metadata_json"]
    followup = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Décris l’image précédente.", "model": "qwen2.5vl:3b"},
    )
    assert followup.status_code == 200
    assert FakeOllama.calls[-1]["messages"][-2]["images"]


def test_image_intent_falls_back_to_chat_when_comfyui_is_unavailable(monkeypatch, tmp_path):
    class UnavailableComfyUI(FakeComfyUI):
        def status(self):
            return {"available": False, "error": "connection refused"}

    settings = SimpleNamespace(
        version="1.0",
        ollama_url="http://127.0.0.1:11434",
        ollama_model="qwen3:8b",
        text_model="qwen3:8b",
        code_model="qwen2.5-coder:7b",
        vision_model="qwen2.5vl:3b",
        router_model="qwen3:8b",
        comfyui_url="http://127.0.0.1:8188",
        comfyui_timeout_seconds=900,
        comfyui_workflow="",
        image_checkpoint="",
        image_width=512,
        image_height=512,
        image_steps=20,
        temperature=0.7,
    )
    monkeypatch.setattr(chat_api, "get_settings", lambda: settings)
    monkeypatch.setattr(chat_api, "ComfyUIClient", UnavailableComfyUI)
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)
    conversation = client.post("/api/conversations", json={}).json()

    response = client.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Génère une image de montagne.", "model": "auto"},
    )

    assert response.status_code == 200
    assert '"specialist": "Texte (repli)"' in response.text
    assert any(
        "ComfyUI indisponible" in message["content"]
        for message in FakeOllama.calls[-1]["messages"]
    )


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


def test_registration_allows_additional_accounts_when_enabled(monkeypatch, tmp_path):
    monkeypatch.setattr(auth, "get_settings", lambda: SimpleNamespace(allow_registration=True))
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    response = client.post(
        "/api/register",
        json={"email": "second@example.com", "password": "un-autre-mot-de-passe"},
    )

    assert response.status_code == 200
    login = client.post(
        "/api/login",
        json={"email": "second@example.com", "password": "un-autre-mot-de-passe"},
    )
    assert login.status_code == 200
    assert client.get("/api/me").json()["email"] == "second@example.com"


def test_registration_can_be_disabled_after_first_account(monkeypatch, tmp_path):
    monkeypatch.setattr(auth, "get_settings", lambda: SimpleNamespace(allow_registration=False))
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
    logo = client.get("/assets/jarvis-icon.jpg")

    assert response.status_code == 200
    assert logo.status_code == 200
    assert logo.headers["content-type"] == "image/jpeg"
    assert 'src="/assets/jarvis-icon.jpg"' in response.text
    assert 'name="jarvis-ui-version" content="2026-11-30.4"' in response.text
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
    assert 'id="composer-wrap"' in response.text


def test_admin_can_view_counts_change_roles_and_delete_accounts(monkeypatch, tmp_path):
    monkeypatch.setattr(auth, "get_settings", lambda: SimpleNamespace(allow_registration=True))
    admin = create_client(monkeypatch, tmp_path)
    user = TestClient(admin.app)
    register_and_login(admin)

    assert user.post(
        "/api/register",
        json={"email": "second@example.com", "password": "un-autre-mot-de-passe"},
    ).status_code == 200
    assert user.post(
        "/api/login",
        json={"email": "second@example.com", "password": "un-autre-mot-de-passe"},
    ).status_code == 200
    conversation = user.post("/api/conversations", json={}).json()
    response = user.post(
        f"/api/conversations/{conversation['id']}/messages",
        json={"message": "Bonjour"},
    )
    assert response.status_code == 200

    assert user.get("/api/admin/users").status_code == 403
    users = admin.get("/api/admin/users").json()["users"]
    target = next(item for item in users if item["email"] == "second@example.com")
    assert target["conversation_count"] == 1
    assert target["message_count"] == 2
    assert target["is_online"] is True

    assert admin.patch(f"/api/admin/users/{target['id']}", json={"role": "admin"}).status_code == 200
    assert admin.delete(f"/api/admin/users/{target['id']}").status_code == 200
    assert user.get("/api/me").json()["authenticated"] is False


def test_admin_cannot_change_or_delete_own_account(monkeypatch, tmp_path):
    client = create_client(monkeypatch, tmp_path)
    register_and_login(client)

    assert client.patch("/api/admin/users/1", json={"role": "user"}).status_code == 400
    assert client.delete("/api/admin/users/1").status_code == 400
