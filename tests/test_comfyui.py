import pytest

from app.comfyui import ComfyUIClient, ComfyUIError
from app.config import Settings


def test_default_workflow_uses_configured_checkpoint_and_dimensions():
    settings = Settings(
        image_checkpoint="sd15.safetensors",
        image_width=512,
        image_height=512,
        image_steps=24,
    )

    workflow = ComfyUIClient("http://127.0.0.1:8188")._workflow(
        settings, "a ripe banana", "blurry"
    )

    assert workflow["1"]["inputs"]["ckpt_name"] == "sd15.safetensors"
    assert workflow["2"]["inputs"]["text"] == "a ripe banana"
    assert workflow["4"]["inputs"]["width"] == 512
    assert workflow["5"]["inputs"]["steps"] == 24
    assert workflow["7"]["class_type"] == "SaveImage"


def test_generation_requires_a_configured_workflow_or_checkpoint():
    with pytest.raises(ComfyUIError, match="aucun checkpoint"):
        ComfyUIClient("http://127.0.0.1:8188")._workflow(
            Settings(), "a ripe banana", ""
        )


def test_custom_workflow_substitutes_prompt_parameters(tmp_path):
    workflow_path = tmp_path / "workflow.json"
    workflow_path.write_text(
        '{"1":{"class_type":"CLIPTextEncode","inputs":{"text":"{{prompt}}"}}}'
    )
    settings = Settings(
        comfyui_workflow=str(workflow_path),
        image_width=640,
        image_height=512,
        image_steps=16,
    )

    workflow = ComfyUIClient("http://127.0.0.1:8188")._workflow(
        settings, "a banana", "low quality"
    )

    assert workflow["1"]["inputs"]["text"] == "a banana"
