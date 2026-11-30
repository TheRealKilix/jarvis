import json

from app.model_router import route_message


def test_router_uses_conversation_context_and_can_chain_specialists():
    observed = {}

    def classifier(messages, **kwargs):
        observed["messages"] = messages
        observed["kwargs"] = kwargs
        return json.dumps(
            {
                "specialist": "code",
                "chain": ["vision", "code"],
                "prompt": "",
            }
        )

    route = route_message(
        message="Écris le code correspondant à ce schéma.",
        history=[{"role": "user", "content": "Analyse ce schéma."}],
        installed_models=["qwen3:8b", "qwen2.5vl:3b", "qwen2.5-coder:7b"],
        configured_models={
            "general": "qwen3:8b",
            "vision": "qwen2.5vl:3b",
            "code": "qwen2.5-coder:7b",
        },
        router_model="qwen3:8b",
        classifier=classifier,
    )

    assert route.chain == ("vision", "code")
    assert route.model == "qwen2.5-coder:7b"
    assert route.label == "Vision → Programmation"
    assert observed["messages"][1]["content"] == "Analyse ce schéma."
    assert observed["kwargs"]["model"] == "qwen3:8b"


def test_router_falls_back_when_classification_is_unavailable():
    route = route_message(
        message="Génère une banane photoréaliste sur fond blanc.",
        history=[],
        installed_models=["qwen3:8b", "qwen2.5-coder:7b"],
        configured_models={"general": "qwen3:8b", "code": "qwen2.5-coder:7b"},
        router_model="qwen3:8b",
        classifier=lambda *args, **kwargs: "not json",
    )

    assert route.specialist == "image_generation"
    assert route.prompt == "Génère une banane photoréaliste sur fond blanc."


def test_unavailable_manual_selection_falls_back_to_automatic_routing():
    route = route_message(
        message="Bonjour",
        history=[],
        installed_models=["qwen3:8b"],
        configured_models={"general": "qwen3:8b"},
        router_model="qwen3:8b",
        classifier=lambda *args, **kwargs: json.dumps(
            {"specialist": "general", "chain": ["general"], "prompt": ""}
        ),
        selected_model="removed-model:latest",
    )

    assert route.specialist == "general"
    assert route.model == "qwen3:8b"


def test_image_attachment_uses_vision_model_when_manual_text_model_is_selected():
    route = route_message(
        message="Décris cette image.",
        history=[],
        installed_models=["qwen3:8b", "qwen2.5vl:3b"],
        configured_models={"general": "qwen3:8b", "vision": "qwen2.5vl:3b"},
        router_model="qwen3:8b",
        classifier=lambda *args, **kwargs: "",
        selected_model="qwen3:8b",
        has_images=True,
    )

    assert route.specialist == "vision"
    assert route.model == "qwen2.5vl:3b"


def test_image_attachment_errors_clearly_when_no_vision_model_is_installed():
    try:
        route_message(
            message="Décris cette image.",
            history=[],
            installed_models=["qwen3:8b"],
            configured_models={"general": "qwen3:8b", "vision": "qwen2.5vl:3b"},
            router_model="qwen3:8b",
            classifier=lambda *args, **kwargs: "",
            has_images=True,
        )
    except ValueError as exc:
        assert "Aucun modèle de vision compatible" in str(exc)
    else:
        raise AssertionError("Expected a clear error when no vision model is installed")
