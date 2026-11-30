from __future__ import annotations

import asyncio
import base64
import binascii
import concurrent.futures
import json
import logging
import queue
import re
import threading
import time
import uuid
from collections.abc import Iterator
from copy import copy
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

import psutil
import requests
from fastapi import FastAPI, HTTPException, Request, Response
from fastapi.responses import FileResponse, StreamingResponse

from app import conversations as conversation_store
from app.android_control import (
    AndroidAction,
    classify_android_action,
    looks_like_android_intent,
    parse_simple_android_action,
)
from app.auth import (
    authenticate_user,
    create_user,
    delete_session_for_request,
    delete_user_account,
    get_ai_preferences,
    get_current_user,
    get_db,
    init_db,
    list_users_for_admin,
    make_session,
    mark_user_offline_if_no_sessions,
    require_admin,
    require_auth,
    set_ai_preferences,
    update_user_role,
)
from app.config import get_settings
from app.comfyui import ComfyUIClient, ComfyUIError, ComfyUIManager
from app.ollama_http import OllamaClient
from app.model_router import ModelRoute, normalize_model_selection, route_message
from app.system_stats import SystemStats
from app.weather import WeatherUnavailableError, extract_location, tomorrow_forecast

logger = logging.getLogger("jarvis.chat")
UI_VERSION = "2026-11-30.4"
IMAGE_OUTPUT_DIR = Path(__file__).resolve().parents[2] / "data" / "generated_images"
SYSTEM_PROMPT = """Tu es JARVIS, l'assistant IA personnel de l'utilisateur.
Présente-toi toujours comme JARVIS, jamais par le nom du modèle Ollama qui te fait fonctionner.
Réponds naturellement dans la langue de l'utilisateur, en français par défaut, et adapte ton ton, ton niveau de détail et tes explications à ses besoins.
Sois chaleureux, direct, fiable et honnête. Si tu ne sais pas quelque chose, dis-le clairement.
Utilise un Markdown lisible. Pour le code, utilise des blocs délimités avec le langage indiqué, par exemple ```python.
N'invente jamais des données en direct (météo, trafic, actualités), des valeurs, des lieux ou des résultats; si tu ne peux pas les vérifier, dis-le clairement sans afficher de texte fictif ou de placeholder.
Ne prétends jamais avoir envoyé, ouvert, lu, recherché, modifié ou supprimé quelque chose sur un appareil ou dans une application. Seul un résultat réel du routeur Android peut confirmer une action. Tu n'as pas accès au contenu des e-mails, des fichiers ou de la galerie sauf si l'utilisateur les joint explicitement au chat; l'agenda n'est accessible que par une action Android autorisée et confirmée. N'invente jamais leur contenu.
Les actions Android passent uniquement par les actions autorisées du routeur; si une demande n'est pas prise en charge ou si l'appareil ne confirme pas l'action, dis clairement qu'elle n'a pas été effectuée.
Ne réponds pas à une frustration par une liste générique de capacités ou de limitations. Évalue la demande précise, utilise le résultat du routeur lorsqu'une action est prise en charge et explique seulement la limite concrète si elle ne l'est pas.
Tu ne peux ni exécuter des commandes sur l'ordinateur, ni accéder à ses fichiers ou à Internet, ni contrôler l'ordinateur. N'affirme jamais avoir effectué une action extérieure. Si une demande nécessite ces capacités, explique cette limite et aide l'utilisateur par des instructions qu'il pourra exécuter lui-même."""
_LIVE_WEATHER_QUERY = re.compile(
    r"(?:\b(?:météo|weather)\b.{0,80}\b(?:aujourd['’]?hui|du jour|"
    r"maintenant|actuel|actuelle|today|now|demain)\b|"
    r"\b(?:aujourd['’]?hui|du jour|maintenant|actuel|actuelle|today|now)\b"
    r".{0,80}\b(?:météo|weather)\b|"
    r"\b(?:température|temperature|prévisions?|forecast)\b.{0,80}"
    r"\b(?:aujourd['’]?hui|demain|cette semaine|maintenant|actuel|actuelle|today|tomorrow|now)\b|"
    r"\b(?:aujourd['’]?hui|demain|maintenant|actuel|actuelle|today|tomorrow|now)\b.{0,80}"
    r"\b(?:température|temperature|prévisions?|forecast)\b)",
    re.IGNORECASE,
)
_BARE_ACTION_CONFIRMATION = re.compile(
    r"^(?:(?:ok(?:ay)?|oui|d['’]accord)(?:\s*[,;]?\s*bah)?\s+)?"
    r"(?:fais[- ]le|envoie[- ]le|lance[- ]le|vas-y|oui)[.!? ]*$",
    re.IGNORECASE,
)
_EXTERNAL_ACTION_CONTEXT = re.compile(
    r"\b(?:je peux|je vais|je viens de|souhaitez-vous|préfériez-vous|"
    r"préférez-vous|voulez-vous|action exécutée|action simulée|simulé|simuler|"
    r"aucun téléphone|aucune action|n’a pas été effectué|n'a pas été effectué)\b"
    r".{0,240}\b(?:e-?mail|message|outlook|spotify|whatsapp|appel|conversation|"
    r"action|envoy|cré|simul)\w*\b|"
    r"\b(?:e-?mail|message|outlook|spotify|whatsapp|appel|conversation|action)\b"
    r".{0,240}\b(?:je peux|je vais|action exécutée|action simulée|simulé|"
    r"simuler|envoy|cré)\w*\b",
    re.IGNORECASE,
)


def create_app() -> FastAPI:
    init_db()
    settings = copy(get_settings())
    app = FastAPI(title="JARVIS", version=settings.version)
    client = OllamaClient(
        settings.ollama_url,
        settings.ollama_model,
        getattr(settings, "ollama_timeout_seconds", 600),
    )
    comfy = ComfyUIClient(
        getattr(settings, "comfyui_url", "http://127.0.0.1:8188"),
        getattr(settings, "comfyui_timeout_seconds", 900),
    )
    comfy_manager = ComfyUIManager(
        getattr(settings, "comfyui_directory", ""),
        getattr(settings, "comfyui_python", ""),
        getattr(settings, "comfyui_url", "http://127.0.0.1:8188"),
        Path(__file__).resolve().parents[2] / "logs" / "comfyui.log",
    )
    if getattr(settings, "comfyui_autostart", True):
        app.add_event_handler("startup", comfy_manager.start)
        app.add_event_handler("shutdown", comfy_manager.stop)
    generation_jobs: dict[str, dict[str, Any]] = {}
    generation_jobs_lock = threading.Lock()
    generation_lock = threading.Lock()
    gpu_state = {"comfy_models_loaded": False}
    model_settings = {
        "general": getattr(settings, "text_model", settings.ollama_model),
        "code": getattr(settings, "code_model", "qwen2.5-coder:7b"),
        "vision": getattr(settings, "vision_model", "qwen2.5vl:3b"),
    }
    image_settings_values = {
        "image_width": getattr(settings, "image_width", 512),
        "image_height": getattr(settings, "image_height", 512),
        "image_steps": getattr(settings, "image_steps", 20),
        "image_checkpoint": getattr(settings, "image_checkpoint", ""),
        "comfyui_workflow": getattr(settings, "comfyui_workflow", ""),
    }
    connection = get_db()
    stored_settings = connection.execute(
        "SELECT setting_key, setting_value FROM system_settings"
    ).fetchall()
    connection.close()
    for row in stored_settings:
        key, value = row["setting_key"], row["setting_value"]
        try:
            decoded = json.loads(value)
        except json.JSONDecodeError:
            decoded = value
        if key.startswith("model.") and key[6:] in model_settings:
            if isinstance(decoded, str):
                model_settings[key[6:]] = decoded
        elif key in image_settings_values:
            image_settings_values[key] = decoded
    for key in ("image_width", "image_height", "image_steps", "image_checkpoint", "comfyui_workflow"):
        setattr(settings, key, image_settings_values[key])

    def save_system_setting(key: str, value: Any) -> None:
        connection = get_db()
        connection.execute(
            """
            INSERT INTO system_settings (setting_key, setting_value, updated_at)
            VALUES (?, ?, ?)
            ON CONFLICT(setting_key) DO UPDATE SET
                setting_value = excluded.setting_value,
                updated_at = excluded.updated_at
            """,
            (key, json.dumps(value, ensure_ascii=False), datetime.now(timezone.utc).isoformat()),
        )
        connection.commit()
        connection.close()

    def generation_metrics() -> dict[str, float | int | None]:
        connection = get_db()
        last = connection.execute(
            "SELECT elapsed_seconds FROM generated_images ORDER BY created_at DESC LIMIT 1"
        ).fetchone()
        cutoff = (datetime.now(timezone.utc) - timedelta(hours=1)).isoformat()
        recent = connection.execute(
            "SELECT elapsed_seconds FROM generated_images WHERE created_at >= ?",
            (cutoff,),
        ).fetchall()
        connection.close()
        return {
            "last_generation_seconds": round(float(last["elapsed_seconds"]), 1) if last else None,
            "generations_last_hour": len(recent),
            "images_per_minute": round(len(recent) / 60, 3),
            "average_generation_seconds": (
                round(sum(float(row["elapsed_seconds"]) for row in recent) / len(recent), 1)
                if recent
                else None
            ),
        }

    def available_models() -> list[str]:
        try:
            models = client.list_models()
        except Exception as exc:
            logger.exception("Unable to retrieve local Ollama models")
            raise HTTPException(status_code=503, detail="Ollama est inaccessible.") from exc
        if not models:
            raise HTTPException(status_code=503, detail="Aucun modèle Ollama installé n'est disponible.")
        return models

    def selected_model(user_id: int, installed: list[str]) -> str:
        preferences = get_ai_preferences(user_id)
        model = normalize_model_selection(preferences.get("model"))
        if model == "auto":
            return "auto"
        if model in installed:
            return model
        return "auto"

    def resolve_model_selection(value: Any, installed: list[str]) -> str:
        model = normalize_model_selection(value)
        if model == "auto" or model in installed:
            return model
        logger.warning("Unknown model selection %r; falling back to automatic routing", value)
        return "auto"

    @app.get("/")
    async def root():
        return FileResponse(
            "web/index.html",
            headers={"Cache-Control": "no-store, no-cache, must-revalidate", "Pragma": "no-cache"},
        )

    @app.get("/assets/jarvis-icon.jpg")
    async def jarvis_icon():
        return FileResponse(
            Path(__file__).resolve().parents[2] / "web" / "assets" / "jarvis-icon.jpg",
            media_type="image/jpeg",
            headers={"Cache-Control": "public, max-age=86400"},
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
        return {
            "authenticated": True,
            "id": user["id"],
            "email": user["email"],
            "role": user["role"],
            "ui_version": UI_VERSION,
        }

    @app.get("/api/admin/users")
    async def admin_list_users(request: Request):
        require_admin(request)
        return {"users": list_users_for_admin()}

    @app.get("/api/admin/server/metrics")
    async def admin_server_metrics(request: Request):
        require_admin(request)
        return {
            "metrics": {**SystemStats.fetch(), **SystemStats.server_details()},
            "sampled_at": datetime.now(timezone.utc).isoformat(),
        }

    @app.patch("/api/admin/users/{user_id}")
    async def admin_update_user(user_id: int, request: Request, payload: dict[str, Any]):
        admin = require_admin(request)
        role = str(payload.get("role", ""))
        try:
            update_user_role(user_id, role, admin["id"])
        except ValueError as exc:
            status_code = 404 if "n’existe plus" in str(exc) else 400
            raise HTTPException(status_code=status_code, detail=str(exc)) from exc
        return {"success": True}

    @app.delete("/api/admin/users/{user_id}")
    async def admin_delete_user(user_id: int, request: Request):
        admin = require_admin(request)
        try:
            delete_user_account(user_id, admin["id"])
        except ValueError as exc:
            status_code = 404 if "n’existe plus" in str(exc) else 400
            raise HTTPException(status_code=status_code, detail=str(exc)) from exc
        return {"success": True}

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
        user = get_current_user(request)
        delete_session_for_request(request)
        if user:
            mark_user_offline_if_no_sessions(user["id"])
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
        return {**SystemStats.fetch(), **generation_metrics()}

    @app.get("/api/android/devices")
    async def list_android_devices(request: Request):
        user = require_auth(request)
        connection = get_db()
        rows = connection.execute(
            "SELECT device_id, device_name, battery_percent, permissions_json, enabled, last_seen "
            "FROM android_devices WHERE user_id = ? ORDER BY last_seen DESC",
            (user["id"],),
        ).fetchall()
        connection.close()
        now = datetime.now(timezone.utc)
        devices = []
        for row in rows:
            last_seen = datetime.fromisoformat(row["last_seen"])
            devices.append(
                {
                    "device_id": row["device_id"],
                    "device_name": row["device_name"],
                    "battery_percent": row["battery_percent"],
                    "permissions": json.loads(row["permissions_json"]),
                    "enabled": bool(row["enabled"]),
                    "connected": bool(row["enabled"])
                    and (now - last_seen).total_seconds() < 60,
                    "last_seen": row["last_seen"],
                }
            )
        return {"devices": devices}

    @app.put("/api/android/devices/{device_id}")
    async def register_android_device(
        device_id: str, request: Request, payload: dict[str, Any]
    ):
        user = require_auth(request)
        if not re.fullmatch(r"[a-fA-F0-9-]{16,64}", device_id):
            raise HTTPException(status_code=400, detail="Identifiant d’appareil invalide.")
        name = str(payload.get("device_name", "")).strip()[:100]
        battery = payload.get("battery_percent")
        permissions = payload.get("permissions", [])
        enabled = payload.get("enabled") is True
        if not name or (battery is not None and (
            not isinstance(battery, int) or isinstance(battery, bool) or not 0 <= battery <= 100
        )):
            raise HTTPException(status_code=400, detail="État de l’appareil invalide.")
        if (
            not isinstance(permissions, list)
            or len(permissions) > 20
            or any(not isinstance(item, str) or len(item) > 80 for item in permissions)
        ):
            raise HTTPException(status_code=400, detail="Liste d’autorisations invalide.")
        now = datetime.now(timezone.utc).isoformat()
        connection = get_db()
        existing = connection.execute(
            "SELECT user_id FROM android_devices WHERE device_id = ?", (device_id,)
        ).fetchone()
        if existing and existing["user_id"] != user["id"]:
            connection.close()
            raise HTTPException(status_code=409, detail="Cet appareil est déjà associé à un autre compte.")
        connection.execute(
            """
            INSERT INTO android_devices
                (device_id, user_id, device_name, battery_percent, permissions_json, enabled, last_seen)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(device_id) DO UPDATE SET
                device_name = excluded.device_name,
                battery_percent = excluded.battery_percent,
                permissions_json = excluded.permissions_json,
                enabled = excluded.enabled,
                last_seen = excluded.last_seen
            """,
            (
                device_id,
                user["id"],
                name,
                battery,
                json.dumps(permissions),
                int(enabled),
                now,
            ),
        )
        connection.commit()
        connection.close()
        return {"success": True, "device_id": device_id, "enabled": enabled}

    @app.delete("/api/android/devices/{device_id}")
    async def revoke_android_device(device_id: str, request: Request):
        user = require_auth(request)
        now = datetime.now(timezone.utc).isoformat()
        connection = get_db()
        cursor = connection.execute(
            "UPDATE android_devices SET enabled = 0, last_seen = ? "
            "WHERE device_id = ? AND user_id = ?",
            (now, device_id, user["id"]),
        )
        connection.execute(
            "UPDATE android_commands SET status = 'failed', "
            "result_json = ?, updated_at = ? "
            "WHERE device_id = ? AND user_id = ? AND status IN ('pending', 'dispatched')",
            (
                json.dumps({"message": "Le contrôle de cet appareil a été révoqué."}),
                now,
                device_id,
                user["id"],
            ),
        )
        connection.commit()
        connection.close()
        if not cursor.rowcount:
            raise HTTPException(status_code=404, detail="Appareil introuvable.")
        return {"success": True}

    @app.get("/api/android/devices/{device_id}/commands/next")
    async def poll_android_command(device_id: str, request: Request, wait_seconds: int = 20):
        user = require_auth(request)
        wait_seconds = min(max(wait_seconds, 0), 25)
        deadline = time.monotonic() + wait_seconds
        while True:
            connection = get_db()
            device = connection.execute(
                "SELECT enabled FROM android_devices WHERE device_id = ? AND user_id = ?",
                (device_id, user["id"]),
            ).fetchone()
            if not device or not device["enabled"]:
                connection.close()
                raise HTTPException(status_code=403, detail="Appareil désactivé ou non associé.")
            connection.execute(
                "UPDATE android_devices SET last_seen = ? WHERE device_id = ?",
                (datetime.now(timezone.utc).isoformat(), device_id),
            )
            command = connection.execute(
                "SELECT id, action, parameters_json, requires_confirmation FROM android_commands "
                "WHERE device_id = ? AND user_id = ? AND status = 'pending' "
                "ORDER BY created_at LIMIT 1",
                (device_id, user["id"]),
            ).fetchone()
            if command:
                now = datetime.now(timezone.utc).isoformat()
                connection.execute(
                    "UPDATE android_commands SET status = 'dispatched', updated_at = ? "
                    "WHERE id = ? AND status = 'pending'",
                    (now, command["id"]),
                )
                connection.execute(
                    "UPDATE android_devices SET last_seen = ? WHERE device_id = ?",
                    (now, device_id),
                )
                connection.commit()
                connection.close()
                return {
                    "command": {
                        "id": command["id"],
                        "action": command["action"],
                        "parameters": json.loads(command["parameters_json"]),
                        "requires_confirmation": bool(command["requires_confirmation"]),
                    }
                }
            connection.close()
            if time.monotonic() >= deadline:
                return {"command": None}
            await asyncio.sleep(0.5)

    @app.post("/api/android/devices/{device_id}/commands/{command_id}/result")
    async def report_android_command_result(
        device_id: str,
        command_id: str,
        request: Request,
        payload: dict[str, Any],
    ):
        user = require_auth(request)
        status = payload.get("status")
        result = payload.get("result")
        if status not in {"completed", "failed", "requires_confirmation"}:
            raise HTTPException(status_code=400, detail="État de résultat invalide.")
        if not isinstance(result, dict) or len(json.dumps(result, ensure_ascii=False)) > 4000:
            raise HTTPException(status_code=400, detail="Résultat d’action invalide.")
        connection = get_db()
        cursor = connection.execute(
            "UPDATE android_commands SET status = ?, result_json = ?, updated_at = ? "
            "WHERE id = ? AND device_id = ? AND user_id = ? AND status = 'dispatched'",
            (
                status,
                json.dumps(result, ensure_ascii=False),
                datetime.now(timezone.utc).isoformat(),
                command_id,
                device_id,
                user["id"],
            ),
        )
        connection.commit()
        connection.close()
        if not cursor.rowcount:
            raise HTTPException(status_code=404, detail="Commande introuvable ou déjà terminée.")
        return {"success": True}

    @app.get("/api/image-settings")
    async def image_settings(request: Request):
        require_auth(request)
        comfy_status = comfy.status()
        checkpoints: list[str] = []
        checkpoint_error = None
        if comfy_status.get("available"):
            try:
                checkpoints = comfy.list_checkpoints()
            except ComfyUIError as exc:
                checkpoint_error = str(exc)
        return {
            "comfyui": comfy_status,
            "checkpoints": checkpoints,
            "checkpoint_error": checkpoint_error,
            "workflow_configured": bool(
                image_settings_values["comfyui_workflow"]
                or image_settings_values["image_checkpoint"]
            ),
            "image_width": image_settings_values["image_width"],
            "image_height": image_settings_values["image_height"],
            "image_steps": image_settings_values["image_steps"],
            "image_checkpoint": image_settings_values["image_checkpoint"],
            "comfyui_workflow": image_settings_values["comfyui_workflow"],
            "comfyui_url": comfy.base_url,
            "specialists": model_settings,
            "ram_available_gb": round(psutil.virtual_memory().available / 1024**3, 2),
            "generation_metrics": generation_metrics(),
        }

    @app.put("/api/image-settings")
    async def update_image_settings(request: Request, payload: dict[str, Any]):
        require_admin(request)
        updates: dict[str, Any] = {}
        for key, lower, upper in (
            ("image_width", 256, 1024),
            ("image_height", 256, 1024),
            ("image_steps", 1, 50),
        ):
            if key not in payload:
                continue
            value = payload[key]
            if not isinstance(value, int) or isinstance(value, bool) or not lower <= value <= upper:
                raise HTTPException(
                    status_code=400,
                    detail=f"{key} doit être un entier entre {lower} et {upper}.",
                )
            if key != "image_steps" and value % 64:
                raise HTTPException(status_code=400, detail=f"{key} doit être un multiple de 64.")
            updates[key] = value

        if "image_checkpoint" in payload:
            checkpoint = payload["image_checkpoint"]
            if not isinstance(checkpoint, str) or len(checkpoint) > 200:
                raise HTTPException(status_code=400, detail="Checkpoint invalide.")
            updates["image_checkpoint"] = checkpoint.strip()

        if "comfyui_workflow" in payload:
            workflow = payload["comfyui_workflow"]
            if not isinstance(workflow, str) or len(workflow) > 1024:
                raise HTTPException(status_code=400, detail="Chemin de workflow invalide.")
            workflow = workflow.strip()
            if workflow and not Path(workflow).expanduser().is_file():
                raise HTTPException(status_code=400, detail="Le fichier workflow indiqué n’existe pas.")
            updates["comfyui_workflow"] = workflow
        for key, value in updates.items():
            image_settings_values[key] = value
            setattr(settings, key, value)
            save_system_setting(key, value)
        return {
            "success": True,
            "settings": {
                key: value
                for key, value in image_settings_values.items()
                if key != "comfyui_workflow"
            },
        }

    @app.put("/api/model-settings")
    async def update_model_settings(request: Request, payload: dict[str, Any]):
        require_admin(request)
        installed = available_models()
        updates = payload.get("specialists")
        if not isinstance(updates, dict) or not updates:
            raise HTTPException(status_code=400, detail="Choisissez les modèles des spécialistes.")
        if any(key not in model_settings for key in updates):
            raise HTTPException(status_code=400, detail="Spécialité inconnue.")
        for specialist, model in updates.items():
            if not isinstance(model, str) or model not in installed:
                raise HTTPException(
                    status_code=400,
                    detail=f"Le modèle configuré pour {specialist} n’est pas installé.",
                )
        for specialist, model in updates.items():
            model_settings[specialist] = model
            save_system_setting(f"model.{specialist}", model)
        return {"success": True, "specialists": model_settings}

    @app.get("/api/ai-settings")
    async def get_settings_for_user(request: Request):
        user = require_auth(request)
        models = available_models()
        return {
            "provider": "ollama",
            "model": selected_model(user["id"], models),
            "temperature": settings.temperature,
            "available_models": models,
            "specialists": model_settings,
        }

    @app.put("/api/ai-settings")
    async def update_settings_for_user(request: Request, payload: dict[str, Any]):
        user = require_auth(request)
        installed = available_models()
        model = resolve_model_selection(payload.get("model"), installed)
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

    @app.get("/api/conversations/{conversation_id}/images")
    async def list_generated_images(conversation_id: str, request: Request):
        user = require_auth(request)
        if conversation_store.get_conversation(user["id"], conversation_id) is None:
            raise HTTPException(status_code=404, detail="Conversation introuvable.")
        connection = get_db()
        rows = connection.execute(
            """
            SELECT id, prompt, model, elapsed_seconds, created_at
            FROM generated_images
            WHERE user_id = ? AND conversation_id = ?
            ORDER BY created_at DESC
            """,
            (user["id"], conversation_id),
        ).fetchall()
        connection.close()
        return {
            "images": [
                {**dict(row), "url": f"/api/generated-images/{row['id']}"}
                for row in rows
            ]
        }

    @app.get("/api/generated-images/{generation_id}")
    async def get_generated_image(generation_id: str, request: Request):
        user = require_auth(request)
        connection = get_db()
        row = connection.execute(
            "SELECT filename FROM generated_images WHERE id = ? AND user_id = ?",
            (generation_id, user["id"]),
        ).fetchone()
        connection.close()
        if row is None:
            raise HTTPException(status_code=404, detail="Image introuvable.")
        image_path = IMAGE_OUTPUT_DIR / row["filename"]
        if not image_path.is_file():
            raise HTTPException(status_code=404, detail="Le fichier image n’est plus disponible.")
        return FileResponse(image_path, media_type="image/png")

    @app.get("/api/image-generations/{generation_id}")
    async def get_image_generation(generation_id: str, request: Request):
        user = require_auth(request)
        with generation_jobs_lock:
            job = generation_jobs.get(generation_id)
            if not job or job["user_id"] != user["id"]:
                raise HTTPException(status_code=404, detail="Génération introuvable.")
            return {
                "id": generation_id,
                "status": job["status"],
                "progress": job["progress"],
                "steps": job["steps"],
                "elapsed_seconds": round(time.monotonic() - job["started"], 1),
            }

    @app.post("/api/image-generations/{generation_id}/cancel")
    async def cancel_image_generation(generation_id: str, request: Request):
        user = require_auth(request)
        with generation_jobs_lock:
            job = generation_jobs.get(generation_id)
            if not job or job["user_id"] != user["id"]:
                raise HTTPException(status_code=404, detail="Génération introuvable.")
            if job["status"] in {"completed", "failed", "cancelled"}:
                return {"success": True, "status": job["status"]}
            job["cancel_event"].set()
            job["status"] = "cancelling"
        return {"success": True, "status": "cancelling"}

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
        selected: str,
        images: list[dict[str, str]],
    ) -> StreamingResponse:
        if conversation_store.get_conversation(user_id, conversation_id) is None:
            raise HTTPException(status_code=404, detail="Conversation introuvable.")
        history = [
            item
            for item in conversation_store.get_messages(conversation_id)
            if item["role"] in {"user", "assistant"}
        ]
        android_action = (
            parse_simple_android_action(message, history) if not images else None
        )
        if (
            android_action is None
            and _BARE_ACTION_CONFIRMATION.fullmatch(message.strip())
            and history
            and history[-1].get("role") == "assistant"
            and _EXTERNAL_ACTION_CONTEXT.search(
                str(history[-1].get("content", ""))
            )
        ):
            android_action = AndroidAction(
                "UNSUPPORTED_ACTION",
                {
                    "message": "Aucune action externe n’est en attente. Je n’ai créé ni envoyé quoi que ce soit; donnez une commande précise pour préparer l’action prise en charge."
                },
            )
        weather_followup = bool(
            not images
            and history
            and history[-1].get("role") == "assistant"
            and "Pour quelle ville veux-tu la prévision de demain" in str(
                history[-1].get("content", "")
            )
            and re.fullmatch(r"[\wÀ-ÿ'’ .-]{2,60}", message.strip())
        )
        live_weather_request = bool(
            not images and (_LIVE_WEATHER_QUERY.search(message) or weather_followup)
        )
        android_intent_candidate = not images and (
            android_action is not None or looks_like_android_intent(message)
        )
        installed = [] if android_intent_candidate or live_weather_request else available_models()
        if not android_intent_candidate:
            selected = resolve_model_selection(selected, installed)
        conversation_store.add_message(
            user_id,
            conversation_id,
            "user",
            message,
            json.dumps({"images": images}, ensure_ascii=False) if images else "{}",
        )

        def generate() -> Iterator[str]:
            answer: list[str] = []
            started = time.perf_counter()
            generation_id: str | None = None
            cancel_event: threading.Event | None = None
            action = android_action
            draft_text: str | None = None
            email_draft_summary: str | None = None
            request_models = installed
            request_selection = selected
            try:
                if (
                    action is None
                    and not images
                    and looks_like_android_intent(message)
                ):
                    yield (
                        "data: "
                        + json.dumps(
                            {"type": "status", "status": "Compréhension de la commande téléphone"},
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                    try:
                        android_models = client.list_models()
                        android_model = getattr(settings, "android_model", "gemma3:4b")
                        if android_model in android_models:
                            action = classify_android_action(
                                message, client.chat, android_model
                            )
                    except (requests.RequestException, RuntimeError, ValueError) as exc:
                        logger.info("Android action classification unavailable: %s", exc)
                if action and action.action == "DRAFT_MESSAGE":
                    draft_models = client.list_models()
                    draft_model = (
                        selected
                        if selected in draft_models
                        else model_settings["general"]
                        if model_settings["general"] in draft_models
                        else draft_models[0]
                        if draft_models
                        else ""
                    )
                    if not draft_model:
                        raise RuntimeError(
                            "Aucun modèle Ollama installé ne peut rédiger le brouillon."
                        )
                    while not generation_lock.acquire(timeout=0.25):
                        yield (
                            "data: "
                            + json.dumps(
                                {"type": "status", "status": "Rédaction du brouillon"},
                                ensure_ascii=False,
                            )
                            + "\n\n"
                        )
                    try:
                        client.unload_models_except(draft_model)
                        draft = client.chat(
                            [
                                {
                                    "role": "system",
                                    "content": (
                                        "Rédige uniquement un SMS court en français selon le style demandé. "
                                        "N'invente aucun souvenir, événement ou détail personnel. "
                                        "N'ajoute ni destinataire ni commentaire, et ne prétends pas l'envoyer. "
                                        "Maximum 400 caractères."
                                    ),
                                },
                                {
                                    "role": "user",
                                    "content": str(action.parameters.get("style", "")),
                                },
                            ],
                            model=draft_model,
                            temperature=0.4,
                            stream=False,
                        )
                    finally:
                        generation_lock.release()
                    if not isinstance(draft, str):
                        raise RuntimeError("Le modèle n’a pas produit un brouillon textuel.")
                    draft_text = draft.strip().strip("\"'«»")
                    if not draft_text or len(draft_text) > 500:
                        raise RuntimeError(
                            "Le brouillon est vide ou trop long; aucun message n’a été préparé."
                        )
                    action = AndroidAction(
                        "PREPARE_MESSAGE",
                        {
                            "contact_name": action.parameters["contact_name"],
                            "message": draft_text,
                            "app": "sms",
                        },
                        requires_confirmation=True,
                    )
                if action and action.action == "DRAFT_EMAIL":
                    draft_models = client.list_models()
                    draft_model = (
                        selected
                        if selected in draft_models
                        else model_settings["general"]
                        if model_settings["general"] in draft_models
                        else draft_models[0]
                        if draft_models
                        else ""
                    )
                    if not draft_model:
                        raise RuntimeError(
                            "Aucun modèle Ollama installé ne peut rédiger le courriel."
                        )
                    while not generation_lock.acquire(timeout=0.25):
                        yield (
                            "data: "
                            + json.dumps(
                                {"type": "status", "status": "Rédaction du brouillon d’e-mail"},
                                ensure_ascii=False,
                            )
                            + "\n\n"
                        )
                    try:
                        client.unload_models_except(draft_model)
                        draft = client.chat(
                            [
                                {
                                    "role": "system",
                                    "content": (
                                        "Rédige un brouillon d’e-mail en français à partir des seules "
                                        "informations données. N’invente aucun nom, date ou fait. "
                                        "Ne l’envoie pas. Retourne uniquement un JSON avec subject "
                                        "(objet, 120 caractères maximum) et body (texte, 3000 caractères "
                                        "maximum)."
                                    ),
                                },
                                {
                                    "role": "user",
                                    "content": str(action.parameters.get("instructions", "")),
                                },
                            ],
                            model=draft_model,
                            temperature=0.2,
                            stream=False,
                            format="json",
                        )
                    finally:
                        generation_lock.release()
                    try:
                        draft_payload = json.loads(draft) if isinstance(draft, str) else None
                    except (ValueError, TypeError) as exc:
                        raise RuntimeError(
                            "Le modèle n’a pas produit un brouillon d’e-mail structuré."
                        ) from exc
                    if not isinstance(draft_payload, dict):
                        raise RuntimeError(
                            "Le modèle n’a pas produit un brouillon d’e-mail structuré."
                        )
                    subject = draft_payload.get("subject")
                    body = draft_payload.get("body")
                    if (
                        not isinstance(subject, str)
                        or not subject.strip()
                        or len(subject.strip()) > 120
                        or not isinstance(body, str)
                        or not body.strip()
                        or len(body.strip()) > 3000
                    ):
                        raise RuntimeError(
                            "Le brouillon d’e-mail est incomplet ou trop long; aucun e-mail n’a été préparé."
                        )
                    email_draft_summary = (
                        f"Objet : {subject.strip()}\n{body.strip()}"
                    )
                    action = AndroidAction(
                        "PREPARE_EMAIL",
                        {
                            "email_address": action.parameters["email_address"],
                            "subject": subject.strip(),
                            "message": body.strip(),
                            "app": action.parameters.get("app", ""),
                        },
                        requires_confirmation=True,
                    )
                if android_intent_candidate and action is None:
                    response_text = (
                        "Aucune action exécutée : je n’ai pas pu identifier avec certitude "
                        "une action Android autorisée. Précisez l’application ou la cible."
                    )
                    conversation_store.add_message(
                        user_id, conversation_id, "assistant", response_text
                    )
                    yield (
                        "data: "
                        + json.dumps(
                            {"type": "chunk", "content": response_text},
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                    yield f"data: {json.dumps({'type': 'done'})}\n\n"
                    return
                if action and action.action == "UNSUPPORTED_ACTION":
                    response_text = str(
                        action.parameters.get(
                            "message", "Android ne permet pas cette action à JARVIS."
                        )
                    )
                    conversation_store.add_message(
                        user_id, conversation_id, "assistant", response_text
                    )
                    yield (
                        "data: "
                        + json.dumps(
                            {"type": "chunk", "content": response_text},
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                    yield f"data: {json.dumps({'type': 'done'})}\n\n"
                    return
                if action:
                    yield (
                        "data: "
                        + json.dumps(
                            {"type": "status", "status": "Envoi au téléphone"},
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                    connection = get_db()
                    cutoff = (
                        datetime.now(timezone.utc) - timedelta(seconds=60)
                    ).isoformat()
                    device = connection.execute(
                        "SELECT device_id FROM android_devices "
                        "WHERE user_id = ? AND enabled = 1 AND last_seen >= ? "
                        "ORDER BY last_seen DESC LIMIT 1",
                        (user_id, cutoff),
                    ).fetchone()
                    if not device:
                        connection.close()
                        offline_message = (
                            "Aucun téléphone JARVIS connecté. Activez le contrôle Android "
                            "dans l’application; aucune action n’a été exécutée."
                        )
                        if draft_text:
                            offline_message += (
                                f" Brouillon proposé, non envoyé : «{draft_text}»."
                            )
                        if email_draft_summary:
                            offline_message += (
                                " Brouillon d’e-mail, non envoyé :\n"
                                + email_draft_summary
                            )
                        yield (
                            "data: "
                            + json.dumps(
                                {
                                    "type": "error",
                                    "message": offline_message,
                                },
                                ensure_ascii=False,
                            )
                            + "\n\n"
                        )
                        return
                    command_id = str(uuid.uuid4())
                    now = datetime.now(timezone.utc).isoformat()
                    connection.execute(
                        """
                        INSERT INTO android_commands
                            (id, user_id, device_id, action, parameters_json,
                             requires_confirmation, status, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, 'pending', ?, ?)
                        """,
                        (
                            command_id,
                            user_id,
                            device["device_id"],
                            action.action,
                            json.dumps(action.parameters, ensure_ascii=False),
                            int(action.requires_confirmation),
                            now,
                            now,
                        ),
                    )
                    connection.commit()
                    connection.close()
                    yield (
                        "data: "
                        + json.dumps(
                            {
                                "type": "specialist",
                                "specialist": "Téléphone Android",
                                "model": "Action sécurisée",
                            },
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                    deadline = time.monotonic() + 55
                    while time.monotonic() < deadline:
                        connection = get_db()
                        row = connection.execute(
                            "SELECT status, result_json FROM android_commands "
                            "WHERE id = ? AND user_id = ?",
                            (command_id, user_id),
                        ).fetchone()
                        connection.close()
                        if row and row["status"] in {
                            "completed",
                            "failed",
                            "requires_confirmation",
                        }:
                            result = json.loads(row["result_json"])
                            response_text = str(
                                result.get("message", "Le téléphone a terminé l’action.")
                            )
                            conversation_store.add_message(
                                user_id, conversation_id, "assistant", response_text
                            )
                            yield (
                                "data: "
                                + json.dumps(
                                    {"type": "chunk", "content": response_text},
                                    ensure_ascii=False,
                                )
                                + "\n\n"
                            )
                            yield f"data: {json.dumps({'type': 'done'})}\n\n"
                            return
                        yield (
                            "data: "
                            + json.dumps(
                                {
                                    "type": "status",
                                    "status": "Le téléphone exécute la commande",
                                },
                                ensure_ascii=False,
                            )
                            + "\n\n"
                        )
                        time.sleep(1)
                    connection = get_db()
                    connection.execute(
                        "UPDATE android_commands SET status = 'failed', "
                        "result_json = ?, updated_at = ? WHERE id = ? AND status IN ('pending', 'dispatched')",
                        (
                            json.dumps(
                                {"message": "Le téléphone n’a pas confirmé l’action à temps."}
                            ),
                            datetime.now(timezone.utc).isoformat(),
                            command_id,
                        ),
                    )
                    connection.commit()
                    connection.close()
                    yield (
                        "data: "
                        + json.dumps(
                            {
                                "type": "error",
                                "message": "Le téléphone n’a pas confirmé l’action à temps.",
                            },
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                    return
                if live_weather_request:
                    weather_location = extract_location(message)
                    if weather_location is None and weather_followup:
                        weather_location = message.strip(" .,!?:;")
                    if weather_location is None:
                        response_text = (
                            "Pour quelle ville veux-tu la prévision de demain ? "
                            "JARVIS n’a pas accès à ta position."
                        )
                    else:
                        try:
                            response_text = tomorrow_forecast(weather_location)
                        except WeatherUnavailableError as exc:
                            response_text = str(exc)
                    conversation_store.add_message(
                        user_id, conversation_id, "assistant", response_text
                    )
                    yield (
                        "data: "
                        + json.dumps(
                            {"type": "chunk", "content": response_text},
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                    yield f"data: {json.dumps({'type': 'done'})}\n\n"
                    return
                if not request_models:
                    request_models = available_models()
                    request_selection = resolve_model_selection(
                        request_selection, request_models
                    )
                yield f"data: {json.dumps({'type': 'status', 'status': 'routing'}, ensure_ascii=False)}\n\n"
                configured_models = {
                    "general": model_settings["general"],
                    "code": model_settings["code"],
                    "vision": model_settings["vision"],
                }
                configured_router = getattr(settings, "router_model", configured_models["general"])
                router_model = (
                    configured_router
                    if configured_router in installed
                    else configured_models["general"]
                    if configured_models["general"] in installed
                    else installed[0]
                )
                while not generation_lock.acquire(timeout=0.25):
                    yield (
                        "data: "
                        + json.dumps(
                            {"type": "status", "status": "En attente des ressources GPU"},
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                try:
                    if gpu_state["comfy_models_loaded"]:
                        comfy.release_models()
                        gpu_state["comfy_models_loaded"] = False
                    route = route_message(
                        message=message,
                        history=history,
                        installed_models=request_models,
                        configured_models=configured_models,
                        router_model=router_model,
                        classifier=client.chat,
                        selected_model=request_selection,
                        has_images=bool(images),
                    )
                finally:
                    generation_lock.release()
                fallback_note = ""
                if route.specialist == "image_generation":
                    engine = comfy.status()
                    if not engine.get("available"):
                        fallback_note = "ComfyUI indisponible : aucune image n’a été générée."
                    elif not (
                        image_settings_values["comfyui_workflow"]
                        or image_settings_values["image_checkpoint"]
                    ):
                        fallback_note = "Aucun checkpoint ou workflow ComfyUI n’est configuré."
                    else:
                        while not generation_lock.acquire(timeout=0.25):
                            yield (
                                "data: "
                                + json.dumps(
                                    {"type": "status", "status": "Libération de la mémoire GPU"},
                                    ensure_ascii=False,
                                )
                                + "\n\n"
                            )
                        try:
                            client.unload_loaded_models()
                            engine = comfy.status()
                            free_vram = engine.get("vram_free")
                            if psutil.virtual_memory().available < 1024**3:
                                fallback_note = "RAM libre insuffisante pour lancer ComfyUI sans risque."
                            elif isinstance(free_vram, (int, float)) and free_vram < 3.5 * 1024**3:
                                fallback_note = "Moins de 3,5 Gio de VRAM sont libres pour Stable Diffusion."
                            elif (
                                "nvidia" not in str(engine.get("device") or "").casefold()
                                and "cuda" not in str(engine.get("device") or "").casefold()
                            ):
                                fallback_note = "ComfyUI n’annonce aucun périphérique NVIDIA/CUDA."
                        finally:
                            generation_lock.release()
                if fallback_note:
                    fallback_model = model_settings["general"]
                    if fallback_model not in installed:
                        fallback_model = installed[0]
                    route = ModelRoute(
                        "general",
                        "Texte (repli)",
                        fallback_model,
                        route.prompt,
                        True,
                        ("general",),
                    )
                yield (
                    "data: "
                    + json.dumps(
                        {
                            "type": "specialist",
                            "specialist": route.label,
                            "model": route.model,
                        },
                        ensure_ascii=False,
                    )
                    + "\n\n"
                )
                if route.specialist == "image_generation":
                    generation_id = str(uuid.uuid4())
                    cancel_event = threading.Event()
                    progress_events: queue.Queue[dict[str, Any]] = queue.Queue()
                    with generation_jobs_lock:
                        completed_jobs = [
                            job_id
                            for job_id, job in generation_jobs.items()
                            if job["status"] in {"completed", "failed", "cancelled"}
                        ]
                        while len(generation_jobs) >= 64 and completed_jobs:
                            generation_jobs.pop(completed_jobs.pop(0), None)
                        if len(generation_jobs) >= 64:
                            raise ComfyUIError("Trop de générations sont en attente; réessayez plus tard.")
                        generation_jobs[generation_id] = {
                            "user_id": user_id,
                            "conversation_id": conversation_id,
                            "status": "queued",
                            "progress": 0,
                            "steps": getattr(settings, "image_steps", 20),
                            "started": time.monotonic(),
                            "cancel_event": cancel_event,
                            "prompt_id": None,
                        }
                    yield (
                        "data: "
                        + json.dumps(
                            {
                                "type": "image_start",
                                "generation_id": generation_id,
                                "prompt": route.prompt,
                                "model": "Stable Diffusion 1.5 · ComfyUI",
                            },
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )

                    def set_prompt_id(prompt_id: str) -> None:
                        with generation_jobs_lock:
                            generation_jobs[generation_id]["prompt_id"] = prompt_id

                    def update_progress(value: int, maximum: int, status: str) -> None:
                        with generation_jobs_lock:
                            job = generation_jobs[generation_id]
                            job["progress"] = value
                            job["steps"] = maximum
                            job["status"] = "running"
                        progress_events.put(
                            {"progress": value, "steps": maximum, "status": status}
                        )

                    def run_generation() -> tuple[bytes, float]:
                        while not generation_lock.acquire(timeout=0.25):
                            if cancel_event.is_set():
                                with generation_jobs_lock:
                                    generation_jobs[generation_id]["status"] = "cancelled"
                                raise InterruptedError("Génération annulée.")
                        try:
                            if cancel_event.is_set():
                                raise InterruptedError("Génération annulée.")
                            with generation_jobs_lock:
                                generation_jobs[generation_id]["status"] = "preparing"
                            client.unload_loaded_models()
                            if psutil.virtual_memory().available < 1024**3:
                                raise ComfyUIError(
                                    "Moins de 1 Gio de RAM est disponible après le déchargement "
                                    "d’Ollama; génération refusée pour éviter un plantage."
                                )
                            status = comfy.status()
                            if not status.get("available"):
                                raise ComfyUIError(
                                    "ComfyUI est indisponible sur "
                                    f"{getattr(settings, 'comfyui_url', 'http://127.0.0.1:8188')}."
                                )
                            device = str(status.get("device") or "")
                            if "nvidia" not in device.casefold() and "cuda" not in device.casefold():
                                raise ComfyUIError(
                                    "ComfyUI n’annonce aucun périphérique NVIDIA/CUDA; "
                                    "aucun calcul CPU de diffusion ne sera lancé."
                                )
                            free_vram = status.get("vram_free")
                            if isinstance(free_vram, (int, float)) and free_vram < 3.5 * 1024**3:
                                raise ComfyUIError(
                                    "VRAM libre inférieure à 3,5 Gio. Fermez ou déchargez "
                                    "les autres modèles avant la génération."
                                )
                            gpu_state["comfy_models_loaded"] = True
                            return comfy.generate(
                                settings,
                                route.prompt,
                                "low quality, blurry, malformed anatomy, artifacts",
                                cancel_event,
                                update_progress,
                                set_prompt_id,
                            )
                        except InterruptedError:
                            with generation_jobs_lock:
                                generation_jobs[generation_id]["status"] = "cancelled"
                            raise
                        except Exception:
                            with generation_jobs_lock:
                                generation_jobs[generation_id]["status"] = "failed"
                            raise
                        finally:
                            generation_lock.release()

                    executor = concurrent.futures.ThreadPoolExecutor(max_workers=1)
                    future = executor.submit(run_generation)
                    try:
                        while not future.done():
                            try:
                                update = progress_events.get(timeout=0.5)
                                yield (
                                    "data: "
                                    + json.dumps(
                                        {
                                            "type": "image_progress",
                                            "generation_id": generation_id,
                                            **update,
                                            "elapsed_seconds": round(time.monotonic() - started, 1),
                                        },
                                        ensure_ascii=False,
                                    )
                                    + "\n\n"
                                )
                            except queue.Empty:
                                yield (
                                    "data: "
                                    + json.dumps(
                                        {
                                            "type": "image_progress",
                                            "generation_id": generation_id,
                                            "status": "Génération en cours",
                                            "elapsed_seconds": round(time.monotonic() - started, 1),
                                        },
                                        ensure_ascii=False,
                                    )
                                    + "\n\n"
                                )
                        image_bytes, elapsed = future.result()
                    except GeneratorExit:
                        cancel_event.set()
                        with generation_jobs_lock:
                            generation_jobs[generation_id]["status"] = "cancelled"
                        raise
                    finally:
                        executor.shutdown(wait=False, cancel_futures=True)

                    IMAGE_OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
                    filename = f"{generation_id}.png"
                    (IMAGE_OUTPUT_DIR / filename).write_bytes(image_bytes)
                    connection = get_db()
                    connection.execute(
                        """
                        INSERT INTO generated_images
                            (id, user_id, conversation_id, filename, prompt, model, elapsed_seconds, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        (
                            generation_id,
                            user_id,
                            conversation_id,
                            filename,
                            route.prompt,
                            "Stable Diffusion 1.5 · ComfyUI",
                            elapsed,
                            datetime.now(timezone.utc).isoformat(),
                        ),
                    )
                    connection.commit()
                    connection.close()
                    conversation_store.add_message(
                        user_id,
                        conversation_id,
                        "assistant",
                        f"Image générée : {route.prompt}",
                        json.dumps(
                            {
                                "generated_image_id": generation_id,
                                "model": "Stable Diffusion 1.5 · ComfyUI",
                                "prompt": route.prompt,
                                "elapsed_seconds": elapsed,
                            },
                            ensure_ascii=False,
                        ),
                    )
                    with generation_jobs_lock:
                        generation_jobs[generation_id]["status"] = "completed"
                    yield (
                        "data: "
                        + json.dumps(
                            {
                                "type": "image",
                                "generation_id": generation_id,
                                "url": f"/api/generated-images/{generation_id}",
                                "prompt": route.prompt,
                                "model": "Stable Diffusion 1.5 · ComfyUI",
                                "elapsed_seconds": round(elapsed, 1),
                            },
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                    yield f"data: {json.dumps({'type': 'done'})}\n\n"
                    return
                context = [{"role": "system", "content": SYSTEM_PROMPT}]
                model_name = (route.model or "").casefold()
                pass_context_images = route.specialist == "vision" or (
                    route.specialist == "manual"
                    and (
                        route.model == model_settings["vision"]
                        or any(name in model_name for name in ("vision", "llava", "moondream", "-vl", "vl:"))
                    )
                )
                if images and pass_context_images:
                    context.append(
                        {
                            "role": "system",
                            "content": (
                                "Une image est jointe au dernier message utilisateur. Tu peux l’analyser : "
                                "décris ce qui est réellement visible et réponds directement à la question. "
                                "Ne prétends pas ne pas pouvoir voir les images."
                            ),
                        }
                    )
                remaining_context_image_bytes = max(
                    0,
                    8 * 1024**2
                    - sum(len(image["data"]) * 3 // 4 for image in images),
                )
                context_image_count = 0
                if fallback_note:
                    context.append(
                        {
                            "role": "system",
                            "content": (
                                f"{fallback_note} Explique honnêtement à l’utilisateur que l’image n’a "
                                "pas été produite et indique la raison. Ne prétends pas avoir créé "
                                "ou enregistré une image."
                            ),
                        }
                    )
                for item in history:
                    prior = {"role": item["role"], "content": item["content"]}
                    try:
                        metadata = json.loads(item.get("metadata_json", "{}"))
                    except (TypeError, json.JSONDecodeError):
                        metadata = {}
                    prior_images = metadata.get("images", []) if isinstance(metadata, dict) else []
                    generated_image_id = (
                        metadata.get("generated_image_id")
                        if isinstance(metadata, dict)
                        else None
                    )
                    if (
                        pass_context_images
                        and generated_image_id
                        and context_image_count < 4
                        and remaining_context_image_bytes > 0
                    ):
                        connection = get_db()
                        generated = connection.execute(
                            """
                            SELECT filename FROM generated_images
                            WHERE id = ? AND user_id = ? AND conversation_id = ?
                            """,
                            (generated_image_id, user_id, conversation_id),
                        ).fetchone()
                        connection.close()
                        if generated:
                            image_path = IMAGE_OUTPUT_DIR / generated["filename"]
                            if (
                                image_path.is_file()
                                and image_path.stat().st_size <= remaining_context_image_bytes
                            ):
                                prior_images = [
                                    *prior_images,
                                    {
                                        "mime_type": "image/png",
                                        "data": base64.b64encode(image_path.read_bytes()).decode("ascii"),
                                    },
                                ]
                    if pass_context_images and prior_images:
                        selected_images = []
                        for image in prior_images:
                            if context_image_count >= 4 or remaining_context_image_bytes <= 0:
                                break
                            if not isinstance(image, dict) or not isinstance(image.get("data"), str):
                                continue
                            image_size = len(image["data"]) * 3 // 4
                            if image_size > remaining_context_image_bytes:
                                continue
                            selected_images.append(image["data"])
                            remaining_context_image_bytes -= image_size
                            context_image_count += 1
                        if selected_images:
                            prior["images"] = selected_images
                    context.append(prior)
                current = {"role": "user", "content": message}
                if images:
                    current["images"] = [image["data"] for image in images]
                context.append(current)
                while not generation_lock.acquire(timeout=0.25):
                    yield (
                        "data: "
                        + json.dumps(
                            {"type": "status", "status": "En attente des ressources GPU"},
                            ensure_ascii=False,
                        )
                        + "\n\n"
                    )
                try:
                    if route.model:
                        client.unload_models_except(route.model)
                    for specialist in route.chain[:-1]:
                        if specialist not in model_settings:
                            continue
                        chain_model = model_settings[specialist]
                        if chain_model not in installed:
                            chain_model = route.model or model_settings["general"]
                        if chain_model not in installed:
                            continue
                        chain_answer = client.chat(
                            context,
                            model=chain_model,
                            temperature=settings.temperature,
                            stream=False,
                        )
                        context.append({"role": "assistant", "content": str(chain_answer)})
                    stream = client.chat(
                        context,
                        model=route.model,
                        temperature=settings.temperature,
                        stream=True,
                    )
                    for chunk in stream:
                        answer.append(chunk)
                        yield f"data: {json.dumps({'type': 'chunk', 'content': chunk}, ensure_ascii=False)}\n\n"
                finally:
                    generation_lock.release()
                if answer:
                    conversation_store.add_message(
                        user_id, conversation_id, "assistant", "".join(answer)
                    )
                logger.info(
                    "Chat completed for model %s in %.1f seconds",
                    route.model,
                    time.perf_counter() - started,
                )
                yield f"data: {json.dumps({'type': 'done'})}\n\n"
            except Exception as exc:
                logger.exception("Chat routing or generation failed")
                if generation_id:
                    with generation_jobs_lock:
                        job = generation_jobs.get(generation_id)
                        if job:
                            job["status"] = (
                                "cancelled"
                                if cancel_event is not None and cancel_event.is_set()
                                else "failed"
                            )
                if isinstance(exc, requests.Timeout):
                    timeout = getattr(settings, "ollama_timeout_seconds", 600)
                    message_text = (
                        f"Ollama n’a pas terminé sa réponse après {timeout} secondes. "
                        "Réessayez ou augmentez OLLAMA_TIMEOUT_SECONDS."
                    )
                elif isinstance(exc, requests.RequestException):
                    message_text = f"Connexion à Ollama échouée : {exc}"
                elif isinstance(exc, (ComfyUIError, InterruptedError, ValueError, RuntimeError)):
                    message_text = str(exc)
                else:
                    message_text = "Le routage ou la réponse de JARVIS a échoué."
                yield (
                    "data: "
                    + json.dumps(
                        {"type": "error", "message": message_text},
                        ensure_ascii=False,
                    )
                    + "\n\n"
                )

        return StreamingResponse(
            generate(),
            media_type="text/event-stream",
            headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
        )

    def validated_images(value: Any) -> list[dict[str, str]]:
        if value is None:
            return []
        if not isinstance(value, list) or len(value) > 4:
            raise HTTPException(status_code=400, detail="Joignez au maximum quatre images.")
        images: list[dict[str, str]] = []
        total_bytes = 0
        allowed_types = {"image/jpeg", "image/png", "image/webp"}
        for item in value:
            if not isinstance(item, dict):
                raise HTTPException(status_code=400, detail="Format d’image invalide.")
            mime_type = item.get("mime_type")
            data = item.get("data")
            if mime_type not in allowed_types or not isinstance(data, str):
                raise HTTPException(status_code=400, detail="Format d’image non pris en charge.")
            try:
                decoded = base64.b64decode(data, validate=True)
            except (ValueError, binascii.Error) as exc:
                raise HTTPException(status_code=400, detail="Données d’image invalides.") from exc
            valid_signature = (
                decoded.startswith(b"\xff\xd8\xff")
                if mime_type == "image/jpeg"
                else decoded.startswith(b"\x89PNG\r\n\x1a\n")
                if mime_type == "image/png"
                else decoded.startswith(b"RIFF") and decoded[8:12] == b"WEBP"
            )
            if not valid_signature:
                raise HTTPException(status_code=400, detail="Le contenu ne correspond pas au format annoncé.")
            total_bytes += len(decoded)
            if total_bytes > 8 * 1024 * 1024:
                raise HTTPException(status_code=413, detail="La taille totale des images dépasse 8 Mo.")
            images.append({"mime_type": mime_type, "data": data})
        return images

    @app.post("/api/conversations/{conversation_id}/messages")
    async def add_conversation_message(conversation_id: str, request: Request, payload: dict[str, Any]):
        user = require_auth(request)
        message = str(payload.get("message", "")).strip()
        if not message:
            raise HTTPException(status_code=400, detail="Le message ne peut pas être vide.")
        models = available_models()
        selected = resolve_model_selection(
            payload.get("model", selected_model(user["id"], models)),
            models,
        )
        return conversation_stream(
            user["id"], conversation_id, message, selected, validated_images(payload.get("images"))
        )

    @app.post("/api/chat/stream")
    async def chat_stream(request: Request, payload: dict[str, Any]):
        user = require_auth(request)
        message = str(payload.get("message", "")).strip()
        if not message:
            raise HTTPException(status_code=400, detail="Le message ne peut pas être vide.")
        models = available_models()
        selected = resolve_model_selection(
            payload.get("model", selected_model(user["id"], models)),
            models,
        )
        conversation_id = str(payload.get("conversation_id") or "")
        if not conversation_id:
            conversation_id = conversation_store.create_conversation(user["id"])["id"]
        return conversation_stream(
            user["id"], conversation_id, message, selected, validated_images(payload.get("images"))
        )

    return app


app = create_app()
