# JARVIS - Quick Start Guide

## 🚀 Launch JARVIS in 1 Click!

### Windows CMD / File Explorer
Simply **double-click `start.bat`** in the JARVIS folder!

### Windows PowerShell
```powershell
.\start.ps1
```

### Command Line
```bash
python -m app.main
```

## 📋 What Happens When You Launch

1. ✓ Checks Python installation (requires 3.12+)
2. ✓ Creates virtual environment if needed
3. ✓ Installs/updates dependencies
4. ✓ Verifies Ollama is running
5. ✓ Creates required directories
6. ✓ Starts JARVIS in interactive mode

## ⚙️ Prerequisites

### Required
- **Python 3.12+** - [Download](https://www.python.org/downloads/)
- **Ollama** - [Download](https://ollama.ai)
- **Model**: `qwen3:8b` (auto-install with Ollama)

### Recommended
- GPU: RTX 3060 or better (6GB+ VRAM)
- RAM: 16GB+
- Storage: 20GB+ free space

## 🔧 One-Time Setup

### 1. Install Ollama
Download and install from https://ollama.ai

### 2. Start Ollama Server
```bash
ollama serve
```

### 3. Pull the Model (in another terminal)
```bash
ollama pull qwen3:8b
```

### 4. Copy Environment File (Optional)
```bash
copy .env.example .env
# Edit .env to customize settings
```

## 💬 Usage

### Interactive Chat
```bash
# After launching JARVIS:
You: Hello JARVIS
JARVIS: Hello! How can I help?

# Available commands:
/help    - Show help
/status  - Show status
/memory  - Show memory stats
/agents  - List agents
/tools   - List tools
/clear   - Clear history
/exit    - Exit JARVIS
```

### Single Question Mode
```bash
python -m app.interfaces.cli ask "What is your name?"
```

### Check Status
```bash
python -m app.interfaces.cli status
```

## 🐛 Troubleshooting

### "Ollama not running"
- Start Ollama: `ollama serve`
- Don't see the model? Install: `ollama pull qwen3:8b`

### "Python not found"
- Install Python 3.12+
- Make sure Python is in your PATH
- Try: `python --version`

### Virtual Environment Issues
- Delete `venv` folder and let `start.bat` recreate it
- Or manually: `python -m venv venv`

### Slow Responses
- Ollama should use GPU automatically
- Check GPU utilization: `nvidia-smi` (if you have NVIDIA)
- Consider running on a machine with better specs

## 📚 More Information

- **Architecture**: See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- **Full README**: See [README.md](README.md)
- **Project Setup**: See [docs/SETUP.md](docs/SETUP.md)

## 🎯 Next Steps

1. Launch JARVIS with `start.bat`
2. Try: "What can you do?"
3. Try: "Current time?"
4. Explore the `/help` command
5. Check out the documentation

---

**Created**: 2026-08-30  
**Status**: ✅ Ready for Production  
**Version**: 1.0.0
