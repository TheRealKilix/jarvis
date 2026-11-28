# JARVIS real training pipeline

JARVIS separates retrieval memory from weight training. A conversation is stored as a scored candidate, but it is not training-eligible until a user approves it.

## Enable a real backend

The current venv reports an RTX 3060 Laptop GPU with 6144 MiB VRAM, but does not contain PyTorch, Transformers, PEFT, Datasets, Accelerate, or bitsandbytes. Install a CUDA-compatible PyTorch build followed by:

```powershell
.\venv\Scripts\python.exe -m pip install -r requirements-training.txt
```

The backend returns `unsupported` with the exact missing dependency instead of producing a fake model when this is not possible.

## Real workflow

1. Approve candidates in the Web UI or with `python -m app.interfaces.cli training-data approve <id>`.
2. Create and validate a dataset with the Dataset API or `dataset` CLI.
3. Start a `lora` or `qlora` job using a Hugging Face model identifier or local model path.
4. The backend writes a real PEFT adapter and tokenizer under `data/checkpoints/job-<id>`.
5. A completed job is registered as a candidate model version. Unsupported or failed jobs are never registered as trained models.
6. Evaluate the model with `EvaluationManager`, compare metrics, then promote or roll back through the registry.

Ollama `Modelfile` creation is intentionally not used as a substitute for training. Converting a PEFT adapter to an Ollama-compatible artifact requires a model-specific merge and GGUF conversion step and remains unsupported until the required local conversion tools are installed.
