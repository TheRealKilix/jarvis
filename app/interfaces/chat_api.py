from __future__ import annotations

import json
import logging
import time
from collections.abc import Iterator
from typing import Any

from fastapi import FastAPI, HTTPException, Request, Response
from fastapi.responses import FileResponse, StreamingResponse

from app import conversations as conversation_store
from app.auth import (
    authenticate_user,
    create_user,
    delete_session_for_request,
    get_ai_preferences,
    get_current_user,
    get_db,
    init_db,
    make_session,
    require_auth,
    set_ai_preferences,
)
from app.config import get_settings
from app.ollama_http import OllamaClient
from app.system_stats import SystemStats

logger = logging.getLogger("jarvis.chat")
UI_VERSION = "2026-11-27"
SYSTEM_PROMPT = """Tu es JARVIS, l'assistant IA personnel de l'utilisateur.
Présente-toi toujours comme JARVIS, jamais par le nom du modèle Ollama qui te fait fonctionner.
Réponds naturellement dans la langue de l'utilisateur, en français par défaut, et adapte ton ton, ton niveau de détail et tes explications à ses besoins.
Sois chaleureux, direct, fiable et honnête. Si tu ne sais pas quelque chose, dis-le clairement.
Utilise un Markdown lisible. Pour le code, utilise des blocs délimités avec le langage indiqué, par exemple ```python.
Tu es ici un assistant de conversation uniquement : tu ne peux ni exécuter des commandes, ni accéder aux fichiers ou à Internet, ni contrôler l'ordinateur. N'affirme jamais avoir effectué une action extérieure. Si une demande nécessite ces capacités, explique cette limite et aide l'utilisateur par des instructions qu'il pourra exécuter lui-même."""


def create_app() -> FastAPI:
    init_db()
    settings = get_settings()
    app = FastAPI(title="JARVIS", version=settings.version)
    client = OllamaClient(settings.ollama_url, settings.ollama_model)

    def available_models() -> list[str]:
        try:
            return client.list_models()
        except Exception as exc:
            logger.exception("Unable to retrieve local Ollama models")
            raise HTTPException(status_code=503, detail="Ollama est inaccessible.") from exc

    def selected_model(user_id: int, installed: list[str]) -> str:
        preferences = get_ai_preferences(user_id)
        if preferences["model"] in installed:
            return preferences["model"]
        if settings.ollama_model in installed:
            return settings.ollama_model
        if installed:
            return installed[0]
        raise HTTPException(status_code=503, detail="Aucun modèle Ollama installé n'est disponible.")

    @app.get("/")
    async def root():
        return FileResponse(
            "web/index.html",
            headers={"Cache-Control": "no-store, no-cache, must-revalidate", "Pragma": "no-cache"},
        )

    @app.get("/favicon.ico")
    async def favicon():
        return Response(status_code=204)

    @app.get("/api/health")
    async def health():
        available = client.is_available()
        return {
            "status": "ok" if available else "degraded",
            "available": available,
            "version": settings.version,
            "ui_version": UI_VERSION,
        }

    @app.get("/api/me")
    async def get_me(request: Request):
        user = get_current_user(request)
        connection = get_db()
        has_users = connection.execute("SELECT 1 FROM users LIMIT 1").fetchone() is not None
        connection.close()
        if not user:
            return {
                "authenticated": False,
                "setup_required": not has_users,
                "ui_version": UI_VERSION,
            }
        return {"authenticated": True, "email": user["email"], "ui_version": UI_VERSION}

    @app.post("/api/register")
    async def register(payload: dict[str, Any]):
        email = str(payload.get("email", "")).strip().lower()
        password = str(payload.get("password", ""))
        confirm = str(payload.get("confirm_password", ""))
        if not email or not password:
            raise HTTPException(status_code=400, detail="Adresse courriel et mot de passe requis.")
        if confirm and password != confirm:
            raise HTTPException(status_code=400, detail="Les mots de passe ne correspondent pas.")
        try:
            user = create_user(email, password, role=None)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        return {"success": True, "email": user["email"]}

    @app.post("/api/login")
    async def login(request: Request, payload: dict[str, Any], response: Response):
        email = str(payload.get("email", "")).strip().lower()
        password = str(payload.get("password", ""))
        user = authenticate_user(email, password)
        if not user:
            raise HTTPException(status_code=401, detail="Adresse courriel ou mot de passe invalide.")
        session_token = make_session(user["id"])
        forwarded_proto = request.headers.get("x-forwarded-proto", "").split(",", 1)[0].strip().lower()
        cookie_secure = request.url.scheme == "https" or forwarded_proto == "https"
        response.set_cookie(
            key="jarvis_session",
            value=session_token,
            httponly=True,
            samesite="strict",
            secure=cookie_secure,
            max_age=7 * 24 * 60 * 60,
        )
        return {"success": True, "email": user["email"]}

    @app.post("/api/logout")
    async def logout(request: Request, response: Response):
        delete_session_for_request(request)
        forwarded_proto = request.headers.get("x-forwarded-proto", "").split(",", 1)[0].strip().lower()
        cookie_secure = request.url.scheme == "https" or forwarded_proto == "https"
        response.delete_cookie(
            "jarvis_session",
            httponly=True,
            samesite="strict",
            secure=cookie_secure,
        )
        return {"success": True}

    @app.get("/api/models")
    async def list_models(request: Request):
        user = require_auth(request)
        models = available_models()
        return {"models": models, "current": selected_model(user["id"], models)}

    @app.get("/api/system/stats")
    async def system_stats(request: Request):
        require_auth(request)
        return SystemStats.fetch()

    @app.get("/api/ai-settings")
    async def get_settings_for_user(request: Request):
        user = require_auth(request)
        models = available_models()
        return {
            "provider": "ollama",
            "model": selected_model(user["id"], models),
            "temperature": settings.temperature,
        }

    @app.put("/api/ai-settings")
    async def update_settings_for_user(request: Request, payload: dict[str, Any]):
        user = require_auth(request)
        model = str(payload.get("model", "")).strip()
        if not model or model not in available_models():
            raise HTTPException(status_code=400, detail="Sélectionnez un modèle Ollama installé.")
        set_ai_preferences(user["id"], "ollama", model)
        return {"provider": "ollama", "model": model}

    @app.get("/api/conversations")
    async def list_conversations(request: Request):
        user = require_auth(request)
        return {"conversations": conversation_store.list_conversations(user["id"])}

    @app.post("/api/conversations")
    async def new_conversation(request: Request, payload: dict[str, Any]):
        user = require_auth(request)
        title = payload.get("title")
        if title is not None and not isinstance(title, str):
            raise HTTPException(status_code=400, detail="Le titre doit être du texte.")
        return conversation_store.create_conversation(user["id"], title)

    @app.get("/api/conversations/{conversation_id}")
    async def load_conversation(conversation_id: str, request: Request):
        user = require_auth(request)
        conversation = conversation_store.get_conversation(user["id"], conversation_id)
        if conversation is None:
            raise HTTPException(status_code=404, detail="Conversation introuvable.")
        messages = [
            message
            for message in conversation_store.get_messages(conversation_id)
            if message["role"] in {"user", "assistant"}
        ]
        return {**conversation, "messages": messages}

    @app.patch("/api/conversations/{conversation_id}")
    async def rename_conversation(conversation_id: str, request: Request, payload: dict[str, Any]):
        user = require_auth(request)
        title = payload.get("title")
        if not isinstance(title, str) or not title.strip():
            raise HTTPException(status_code=400, detail="Un titre non vide est requis.")
        conversation = conversation_store.rename_conversation(user["id"], conversation_id, title)
        if conversation is None:
            raise HTTPException(status_code=404, detail="Conversation introuvable.")
        return conversation

    @app.delete("/api/conversations/{conversation_id}")
    async def remove_conversation(conversation_id: str, request: Request):
        user = require_auth(request)
        if not conversation_store.delete_conversation(user["id"], conversation_id):
            raise HTTPException(status_code=404, detail="Conversation introuvable.")
        return {"success": True}

    def conversation_stream(
        user_id: int,
        conversation_id: str,
        message: str,
        model: str,
    ) -> StreamingResponse:
        if conversation_store.get_conversation(user_id, conversation_id) is None:
            raise HTTPException(status_code=404, detail="Conversation introuvable.")
        installed = available_models()
        if model not in installed:
            raise HTTPException(status_code=400, detail="Le modèle choisi n'est pas installé dans Ollama.")
        conversation_store.add_message(user_id, conversation_id, "user", message)
        messages = [
            {"role": "system", "content": SYSTEM_PROMPT},
            *[
                {"role": item["role"], "content": item["content"]}
                for item in conversation_store.get_messages(conversation_id)
                if item["role"] in {"user", "assistant"}
            ],
        ]

        def generate() -> Iterator[str]:
            answer: list[str] = []
            started = time.perf_counter()
            try:
                stream = client.chat(messages, model=model, temperature=settings.temperature, stream=True)
                for chunk in stream:
                    answer.append(chunk)
                    yield f"data: {json.dumps({'type': 'chunk', 'content': chunk}, ensure_ascii=False)}\n\n"
                if answer:
                    conversation_store.add_message(
                        user_id, conversation_id, "assistant", "".join(answer)
                    )
                logger.info(
                    "Chat completed for model %s in %.1f seconds",
                    model,
                    time.perf_counter() - started,
                )
                yield f"data: {json.dumps({'type': 'done'})}\n\n"
            except Exception:
                logger.exception("Ollama chat failed for model %s", model)
                yield f"data: {json.dumps({'type': 'error', 'message': 'La réponse Ollama a échoué.'}, ensure_ascii=False)}\n\n"

        return StreamingResponse(
            generate(),
            media_type="text/event-stream",
            headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
        )

    @app.post("/api/conversations/{conversation_id}/messages")
    async def add_conversation_message(conversation_id: str, request: Request, payload: dict[str, Any]):
        user = require_auth(request)
        message = str(payload.get("message", "")).strip()
        if not message:
            raise HTTPException(status_code=400, detail="Le message ne peut pas être vide.")
        models = available_models()
        model = str(payload.get("model") or selected_model(user["id"], models))
        if model not in models:
            raise HTTPException(status_code=400, detail="Le modèle choisi n'est pas installé dans Ollama.")
        return conversation_stream(user["id"], conversation_id, message, model)

    @app.post("/api/chat/stream")
    async def chat_stream(request: Request, payload: dict[str, Any]):
        user = require_auth(request)
        message = str(payload.get("message", "")).strip()
        if not message:
            raise HTTPException(status_code=400, detail="Le message ne peut pas être vide.")
        models = available_models()
        model = str(payload.get("model") or selected_model(user["id"], models))
        if model not in models:
            raise HTTPException(status_code=400, detail="Le modèle choisi n'est pas installé dans Ollama.")
        conversation_id = str(payload.get("conversation_id") or "")
        if not conversation_id:
            conversation_id = conversation_store.create_conversation(user["id"])["id"]
        return conversation_stream(user["id"], conversation_id, message, model)

    return app


app = create_app()
