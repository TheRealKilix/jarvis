from __future__ import annotations

import json
import logging
import subprocess
import sys
import threading
import time
import uuid
from collections.abc import Callable
from pathlib import Path
from typing import Any
from urllib.parse import urlencode, urlparse, urlunparse

import requests

from app.config import Settings

logger = logging.getLogger("jarvis.comfyui")


class ComfyUIError(RuntimeError):
    pass


class ComfyUIManager:
    def __init__(self, directory: str, python: str, base_url: str, log_path: Path):
        self.directory = Path(directory).expanduser() if directory else None
        self.python = python
        self.base_url = base_url.rstrip("/")
        self.log_path = log_path
        self.process: subprocess.Popen | None = None

    def start(self) -> None:
        if not self.directory:
            return
        if ComfyUIClient(self.base_url).status().get("available"):
            logger.info("Using the already-running ComfyUI server at %s", self.base_url)
            return
        main_script = self.directory / "main.py"
        if not main_script.is_file():
            logger.error("ComfyUI directory has no main.py: %s", self.directory)
            return
        parsed = urlparse(self.base_url)
        if parsed.hostname not in {"127.0.0.1", "localhost", "::1"}:
            logger.error("Refusing to autostart ComfyUI on a non-local address: %s", self.base_url)
            return
        python = self.python
        if not python:
            candidates = (
                self.directory / "venv" / "Scripts" / "python.exe",
                self.directory / "python_embeded" / "python.exe",
            )
            python = str(next((path for path in candidates if path.is_file()), Path(sys.executable)))
        self.log_path.parent.mkdir(parents=True, exist_ok=True)
        args = [
            python,
            str(main_script),
            "--listen",
            "127.0.0.1",
            "--port",
            str(parsed.port or 8188),
        ]
        try:
            with self.log_path.open("ab") as log_file:
                self.process = subprocess.Popen(
                    args,
                    cwd=self.directory,
                    stdin=subprocess.DEVNULL,
                    stdout=log_file,
                    stderr=subprocess.STDOUT,
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                    shell=False,
                )
        except OSError:
            logger.exception("Could not start ComfyUI from %s", self.directory)

    def stop(self) -> None:
        process = self.process
        if process is None or process.poll() is not None:
            return
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)


class ComfyUIClient:
    def __init__(self, base_url: str, timeout_seconds: int = 900):
        self.base_url = base_url.rstrip("/")
        self.timeout_seconds = timeout_seconds

    def status(self) -> dict[str, Any]:
        try:
            response = requests.get(f"{self.base_url}/system_stats", timeout=3)
            response.raise_for_status()
            payload = response.json()
        except (requests.RequestException, ValueError) as exc:
            return {"available": False, "error": str(exc)}
        devices = payload.get("devices") or []
        device = devices[0] if devices else {}
        return {
            "available": True,
            "device": device.get("name"),
            "vram_total": device.get("vram_total"),
            "vram_free": device.get("vram_free"),
        }

    def list_checkpoints(self) -> list[str]:
        try:
            response = requests.get(
                f"{self.base_url}/object_info/CheckpointLoaderSimple", timeout=5
            )
            response.raise_for_status()
            payload = response.json()
        except (requests.RequestException, ValueError) as exc:
            raise ComfyUIError("Impossible de lire la liste des checkpoints ComfyUI.") from exc
        checkpoint_node = payload.get("CheckpointLoaderSimple", {})
        required = checkpoint_node.get("input", {}).get("required", {})
        values = required.get("ckpt_name", [])
        names = values[0] if values and isinstance(values[0], list) else []
        return [name for name in names if isinstance(name, str)]

    def _workflow(self, settings: Settings, prompt: str, negative_prompt: str) -> dict[str, Any]:
        if settings.comfyui_workflow:
            workflow_path = Path(settings.comfyui_workflow).expanduser()
            try:
                workflow = json.loads(workflow_path.read_text(encoding="utf-8"))
            except (OSError, json.JSONDecodeError) as exc:
                raise ComfyUIError(f"Workflow ComfyUI illisible : {workflow_path}") from exc

            def replace(value: Any) -> Any:
                if isinstance(value, str):
                    return (
                        value.replace("{{prompt}}", prompt)
                        .replace("{{negative_prompt}}", negative_prompt)
                        .replace("{{seed}}", str(uuid.uuid4().int % (2**32)))
                        .replace("{{width}}", str(settings.image_width))
                        .replace("{{height}}", str(settings.image_height))
                        .replace("{{steps}}", str(settings.image_steps))
                    )
                if isinstance(value, list):
                    return [replace(item) for item in value]
                if isinstance(value, dict):
                    return {key: replace(item) for key, item in value.items()}
                return value

            workflow = replace(workflow)
            if not isinstance(workflow, dict) or not workflow:
                raise ComfyUIError("Le workflow ComfyUI doit être un graphe API non vide.")
            return workflow

        if not settings.image_checkpoint:
            raise ComfyUIError(
                "ComfyUI est joignable, mais aucun checkpoint n’est configuré. "
                "Définissez JARVIS_IMAGE_CHECKPOINT ou COMFYUI_WORKFLOW."
            )
        return {
            "1": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": settings.image_checkpoint}},
            "2": {"class_type": "CLIPTextEncode", "inputs": {"text": prompt, "clip": ["1", 1]}},
            "3": {
                "class_type": "CLIPTextEncode",
                "inputs": {"text": negative_prompt, "clip": ["1", 1]},
            },
            "4": {
                "class_type": "EmptyLatentImage",
                "inputs": {
                    "width": settings.image_width,
                    "height": settings.image_height,
                    "batch_size": 1,
                },
            },
            "5": {
                "class_type": "KSampler",
                "inputs": {
                    "seed": uuid.uuid4().int % (2**32),
                    "steps": settings.image_steps,
                    "cfg": 7.0,
                    "sampler_name": "euler",
                    "scheduler": "normal",
                    "denoise": 1.0,
                    "model": ["1", 0],
                    "positive": ["2", 0],
                    "negative": ["3", 0],
                    "latent_image": ["4", 0],
                },
            },
            "6": {"class_type": "VAEDecode", "inputs": {"samples": ["5", 0], "vae": ["1", 2]}},
            "7": {
                "class_type": "SaveImage",
                "inputs": {"filename_prefix": "jarvis", "images": ["6", 0]},
            },
        }

    def _websocket_url(self, client_id: str) -> str:
        parsed = urlparse(self.base_url)
        scheme = "wss" if parsed.scheme == "https" else "ws"
        return urlunparse(
            (scheme, parsed.netloc, "/ws", "", urlencode({"clientId": client_id}), "")
        )

    @staticmethod
    def _images_from_history(history: dict[str, Any], prompt_id: str) -> list[dict[str, str]]:
        entry = history.get(prompt_id, {})
        outputs = entry.get("outputs", {})
        images = [
            image
            for output in outputs.values()
            for image in output.get("images", [])
            if isinstance(image, dict) and image.get("filename")
        ]
        return images

    def generate(
        self,
        settings: Settings,
        prompt: str,
        negative_prompt: str,
        cancel_event: threading.Event,
        on_progress: Callable[[int, int, str], None],
        on_prompt_id: Callable[[str], None],
    ) -> tuple[bytes, float]:
        import websocket

        client_id = str(uuid.uuid4())
        started = time.monotonic()
        workflow = self._workflow(settings, prompt, negative_prompt)
        try:
            socket = websocket.create_connection(self._websocket_url(client_id), timeout=5)
        except (websocket.WebSocketException, OSError) as exc:
            raise ComfyUIError("Impossible d’ouvrir le WebSocket ComfyUI.") from exc

        try:
            try:
                response = requests.post(
                    f"{self.base_url}/prompt",
                    json={"prompt": workflow, "client_id": client_id},
                    timeout=15,
                )
                response.raise_for_status()
                prompt_id = response.json().get("prompt_id")
            except (requests.RequestException, ValueError) as exc:
                raise ComfyUIError("ComfyUI a refusé le workflow envoyé.") from exc
            if not isinstance(prompt_id, str) or not prompt_id:
                raise ComfyUIError("ComfyUI n’a pas retourné d’identifiant de génération.")
            on_prompt_id(prompt_id)
            on_progress(0, settings.image_steps, "En file d’attente")
            socket.settimeout(1)
            deadline = started + settings.comfyui_timeout_seconds
            image_info: dict[str, str] | None = None
            completed = False
            while time.monotonic() < deadline:
                if cancel_event.is_set():
                    self.cancel(prompt_id)
                    raise InterruptedError("Génération annulée.")
                try:
                    frame = socket.recv()
                except websocket.WebSocketTimeoutException:
                    frame = None
                if frame is not None:
                    try:
                        event = json.loads(frame)
                    except (TypeError, json.JSONDecodeError):
                        event = {}
                    event_data = event.get("data", {})
                    if event.get("type") == "progress":
                        value = int(event_data.get("value", 0))
                        maximum = int(event_data.get("max", settings.image_steps))
                        on_progress(value, maximum, "Génération GPU")
                    elif event.get("type") == "execution_error":
                        if event_data.get("prompt_id") == prompt_id:
                            raise ComfyUIError("ComfyUI a rencontré une erreur pendant l’exécution.")
                    elif event.get("type") == "executing" and event_data.get("node") is None:
                        if event_data.get("prompt_id") == prompt_id:
                            completed = True
                try:
                    history_response = requests.get(
                        f"{self.base_url}/history/{prompt_id}", timeout=5
                    )
                    history_response.raise_for_status()
                    image_info = (self._images_from_history(history_response.json(), prompt_id) or [None])[0]
                except (requests.RequestException, ValueError) as exc:
                    raise ComfyUIError("Impossible de lire l’historique ComfyUI.") from exc
                if image_info:
                    break
                if completed:
                    break
            if not image_info:
                raise ComfyUIError("ComfyUI n’a pas produit d’image avant le délai maximal.")
            try:
                image_response = requests.get(
                    f"{self.base_url}/view",
                    params={
                        "filename": image_info["filename"],
                        "subfolder": image_info.get("subfolder", ""),
                        "type": image_info.get("type", "output"),
                    },
                    timeout=30,
                )
                image_response.raise_for_status()
            except requests.RequestException as exc:
                raise ComfyUIError("Impossible de récupérer l’image générée.") from exc
            on_progress(settings.image_steps, settings.image_steps, "Image prête")
            return image_response.content, time.monotonic() - started
        finally:
            socket.close()

    def cancel(self, prompt_id: str) -> None:
        try:
            response = requests.post(f"{self.base_url}/interrupt", timeout=5)
            response.raise_for_status()
            queue_response = requests.post(
                f"{self.base_url}/queue", json={"delete": [prompt_id]}, timeout=5
            )
            queue_response.raise_for_status()
        except requests.RequestException as exc:
            logger.exception("Could not cancel ComfyUI prompt %s", prompt_id)
            raise ComfyUIError("Impossible d’annuler la génération ComfyUI.") from exc

    def release_models(self) -> None:
        try:
            response = requests.post(
                f"{self.base_url}/free",
                json={"unload_models": True, "free_memory": True},
                timeout=15,
            )
            response.raise_for_status()
        except requests.RequestException as exc:
            logger.exception("Could not release ComfyUI model memory")
            raise ComfyUIError("Impossible de libérer la mémoire GPU de ComfyUI.") from exc
