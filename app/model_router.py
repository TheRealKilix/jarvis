from __future__ import annotations

import json
import logging
import re
from dataclasses import dataclass
from typing import Any, Callable

import requests

logger = logging.getLogger("jarvis.model_router")

_SPECIALISTS = {
    "general": "Texte",
    "code": "Programmation",
    "vision": "Vision",
    "image_generation": "Génération d’images",
}
_FALLBACK_INTENT = re.compile(
    r"\b(code|coder|programme|programmer|debug|débog|erreur|exception|stack trace|"
    r"fonction|script|algorithme|python|javascript|typescript|rust|sql)\b",
    re.IGNORECASE,
)
_IMAGE_INTENT = re.compile(
    r"\b(génère|générer|crée|créer|dessine|dessiner|illustre|illustrer|"
    r"generate|create|draw|illustrate)\b.{0,100}\b(image|illustration|photo|dessin|logo|"
    r"poster|picture|artwork|visuel|photoréaliste|photorealistic)\b|"
    r"\b(image|illustration|photo|dessin)\b.{0,100}\b"
    r"(génère|générer|crée|créer|dessine|dessiner|generate|create|draw)\b",
    re.IGNORECASE,
)
_AUTO_MODEL_ALIASES = {
    "",
    "auto",
    "automatic",
    "automatique",
    "automatique · jarvis choisit",
    "automatic · jarvis chooses",
    "choisir un modèle",
    "select an ollama model",
    "sélectionner un modèle ollama installé",
}
_VISION_MODEL_MARKERS = ("vision", "llava", "moondream", "-vl", "vl:")


def _is_vision_model(model: str, configured_vision: str) -> bool:
    folded = model.casefold()
    return model == configured_vision or any(marker in folded for marker in _VISION_MODEL_MARKERS)


def normalize_model_selection(value: Any) -> str:
    if not isinstance(value, str):
        return "auto"
    selection = value.strip()
    folded = selection.casefold()
    if folded in _AUTO_MODEL_ALIASES or folded.startswith(
        ("automatique ·", "automatic ·")
    ):
        return "auto"
    return selection


@dataclass(frozen=True)
class ModelRoute:
    specialist: str
    label: str
    model: str | None
    prompt: str
    automatic: bool
    chain: tuple[str, ...] = ()


def _fallback_specialist(message: str, has_images: bool) -> str:
    if has_images:
        return "vision"
    if _IMAGE_INTENT.search(message):
        return "image_generation"
    if _FALLBACK_INTENT.search(message) or "```" in message:
        return "code"
    return "general"


def _classify_with_model(
    message: str,
    history: list[dict[str, Any]],
    classifier: Callable[..., str],
    router_model: str,
) -> tuple[str, str, tuple[str, ...]]:
    context = [
        {"role": item["role"], "content": str(item["content"])[:1200]}
        for item in history[-6:]
        if item.get("role") in {"user", "assistant"}
    ]
    for item, context_item in zip(
        [item for item in history[-6:] if item.get("role") in {"user", "assistant"}],
        context,
        strict=True,
    ):
        try:
            metadata = json.loads(item.get("metadata_json", "{}"))
        except (TypeError, json.JSONDecodeError):
            metadata = {}
        if isinstance(metadata, dict) and (metadata.get("images") or metadata.get("generated_image_id")):
            context_item["content"] += " [Ce message contient une image.]"
    messages = [
        {
            "role": "system",
            "content": (
                "Classe l’intention du dernier message, en tenant compte du contexte. "
                "Choisis exactement general, code, vision ou image_generation. "
                "image_generation signifie que l’utilisateur demande de produire une nouvelle image; "
                "vision signifie qu’il demande d’analyser une image fournie. "
                "Retourne uniquement un objet JSON avec les clés specialist, chain et prompt. "
                "chain est une liste ordonnée de spécialistes à enchaîner, habituellement un seul; "
                "utilise plusieurs spécialistes uniquement si le résultat de l’un est nécessaire à l’autre. "
                "prompt est une consigne d’image concise et fidèle si specialist vaut image_generation, "
                "sinon une chaîne vide."
            ),
        },
        *context,
        {"role": "user", "content": message},
    ]
    result = classifier(messages, model=router_model, temperature=0, stream=False)
    if not isinstance(result, str):
        raise ValueError("Le routeur n’a pas retourné de texte.")
    match = re.search(r"\{[^{}]*\}", result, re.DOTALL)
    if not match:
        raise ValueError("Réponse de classification non structurée.")
    parsed = json.loads(match.group(0))
    specialist = parsed.get("specialist")
    if specialist not in _SPECIALISTS:
        raise ValueError("Spécialité inconnue dans la réponse du routeur.")
    chain_value = parsed.get("chain", [specialist])
    if (
        not isinstance(chain_value, list)
        or not chain_value
        or len(chain_value) > 3
        or any(item not in _SPECIALISTS for item in chain_value)
    ):
        chain_value = [specialist]
    if chain_value[-1] != specialist:
        chain_value = [*chain_value[:2], specialist]
    chain = tuple(dict.fromkeys(chain_value))
    optimized_prompt = parsed.get("prompt", "")
    return specialist, optimized_prompt if isinstance(optimized_prompt, str) else "", chain


def route_message(
    message: str,
    history: list[dict[str, Any]],
    installed_models: list[str],
    configured_models: dict[str, str],
    router_model: str,
    classifier: Callable[..., str],
    selected_model: str = "auto",
    has_images: bool = False,
) -> ModelRoute:
    selected_model = normalize_model_selection(selected_model)
    if selected_model != "auto":
        if selected_model in installed_models:
            if not has_images or _is_vision_model(
                selected_model, configured_models.get("vision", "")
            ):
                return ModelRoute("manual", "Manuel", selected_model, "", False)
            logger.info(
                "Selected model %r cannot analyze images; selecting an installed vision model",
                selected_model,
            )
        else:
            logger.warning(
                "Selected model %r is unavailable; continuing with automatic routing",
                selected_model,
            )

    prompt = ""
    chain: tuple[str, ...] = ()
    if has_images:
        specialist = "vision"
    else:
        try:
            specialist, prompt, chain = _classify_with_model(
                message, history, classifier, router_model
            )
        except (ValueError, requests.RequestException, RuntimeError) as exc:
            logger.info("Model intent classification fell back to local rules: %s", exc)
            specialist = _fallback_specialist(message, has_images)
            chain = (specialist,)
    if not chain:
        chain = (specialist,)

    if specialist == "image_generation":
        return ModelRoute(
            specialist,
            _SPECIALISTS[specialist],
            None,
            prompt.strip() or message.strip(),
            True,
            chain,
        )

    preferred = configured_models.get(specialist, "")
    fallback = configured_models.get("general", "")
    if specialist == "vision":
        chosen = next(
            (
                model
                for model in installed_models
                if model == preferred or _is_vision_model(model, preferred)
            ),
            "",
        )
        if not chosen:
            raise ValueError(
                "Aucun modèle de vision compatible n’est installé dans Ollama. "
                "Installez ou configurez un modèle vision, par exemple qwen2.5vl."
            )
    else:
        chosen = preferred if preferred in installed_models else fallback
        if chosen not in installed_models and installed_models:
            chosen = installed_models[0]
    if not chosen:
        raise ValueError("Aucun modèle Ollama installé n’est disponible.")
    if preferred not in installed_models:
        logger.warning(
            "Configured %s model %r is unavailable; falling back to %s",
            specialist,
            preferred,
            chosen,
        )
        specialist = "general"
    label = " → ".join(_SPECIALISTS[item] for item in chain) if len(chain) > 1 else _SPECIALISTS[specialist]
    return ModelRoute(specialist, label, chosen, prompt, True, chain)
