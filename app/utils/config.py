"""
Configuration loader for JARVIS
Loads from YAML and environment variables
"""

import os
import logging
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, Optional
from dotenv import load_dotenv
import yaml

logger = logging.getLogger(__name__)

# Load .env file
load_dotenv()


def _env_value(key: str, default: Any, cast=None):
    """Safely read an environment variable without colliding with system PATH values."""
    value = os.getenv(key)
    if value is None:
        return default
    if cast is not None:
        return cast(value)
    return value


def _env_bool(key: str, default: bool) -> bool:
    value = os.getenv(key)
    if value is None:
        return default
    return str(value).strip().lower() in {"1", "true", "yes", "on"}


@dataclass
class OllamaConfig:
    """Ollama configuration"""
    host: str = field(default_factory=lambda: _env_value("OLLAMA_HOST", "http://127.0.0.1:11434"))
    model: str = field(default_factory=lambda: _env_value("OLLAMA_MODEL", "llama3.2:3b"))
    timeout: int = field(default_factory=lambda: _env_value("OLLAMA_TIMEOUT", 60, int))
    check_startup: bool = field(default_factory=lambda: _env_bool("OLLAMA_CHECK_STARTUP", True))
    keep_alive: str = field(default_factory=lambda: _env_value("OLLAMA_KEEP_ALIVE", "10m"))
    context_size: int = field(default_factory=lambda: _env_value("OLLAMA_CONTEXT_SIZE", 2048, int))


@dataclass
class LLMConfig:
    """LLM configuration"""
    timeout: int = field(default_factory=lambda: _env_value("LLM_TIMEOUT", 60, int))
    max_tokens: int = field(default_factory=lambda: _env_value("LLM_MAX_TOKENS", 2048, int))
    temperature: float = field(default_factory=lambda: _env_value("LLM_TEMPERATURE", 0.7, float))
    top_p: float = field(default_factory=lambda: _env_value("LLM_TOP_P", 0.9, float))
    streaming: bool = field(default_factory=lambda: _env_bool("LLM_STREAMING", True))


@dataclass
class MemoryConfig:
    enabled: bool = field(default_factory=lambda: _env_bool("MEMORY_ENABLED", True))
    max_context_items: int = field(default_factory=lambda: _env_value("MEMORY_MAX_CONTEXT_ITEMS", 8, int))


@dataclass
class DatabaseConfig:
    """Database configuration"""
    path: str = field(default_factory=lambda: _env_value("DATABASE_PATH", "./data/memory.db"))
    reset_on_start: bool = field(default_factory=lambda: _env_bool("DATABASE_RESET_ON_START", False))


@dataclass
class WebConfig:
    """Web UI configuration"""
    host: str = field(default_factory=lambda: _env_value("WEB_HOST", "127.0.0.1"))
    port: int = field(default_factory=lambda: _env_value("WEB_PORT", 8000, int))
    debug: bool = field(default_factory=lambda: _env_bool("WEB_DEBUG", True))


@dataclass
class SecurityConfig:
    """Security configuration"""
    enable_validation: bool = field(default_factory=lambda: _env_bool("SECURITY_ENABLE_VALIDATION", True))
    enable_sandbox: bool = field(default_factory=lambda: _env_bool("SECURITY_ENABLE_SANDBOX", True))
    enable_injection_protection: bool = field(default_factory=lambda: _env_bool("SECURITY_ENABLE_INJECTION_PROTECTION", True))
    max_tool_execution_time: int = field(default_factory=lambda: _env_value("SECURITY_MAX_TOOL_EXECUTION_TIME", 300, int))


@dataclass
class JarvisConfig:
    """Main JARVIS configuration"""
    mode: str = field(default_factory=lambda: _env_value("JARVIS_MODE", "development"))
    debug: bool = field(default_factory=lambda: _env_bool("JARVIS_DEBUG", True))
    log_level: str = field(default_factory=lambda: _env_value("JARVIS_LOG_LEVEL", "INFO"))
    name: str = field(default_factory=lambda: _env_value("JARVIS_NAME", "JARVIS"))
    language: str = field(default_factory=lambda: _env_value("JARVIS_LANGUAGE", "fr"))

    ollama: OllamaConfig = field(default_factory=OllamaConfig)
    llm: LLMConfig = field(default_factory=LLMConfig)
    memory: MemoryConfig = field(default_factory=MemoryConfig)
    database: DatabaseConfig = field(default_factory=DatabaseConfig)
    web: WebConfig = field(default_factory=WebConfig)
    security: SecurityConfig = field(default_factory=SecurityConfig)

    # Custom fields from YAML
    _yaml_data: Dict[str, Any] = field(default_factory=dict, init=False, repr=False)


def load_yaml_config(config_path: str = "config.yaml") -> Dict[str, Any]:
    """Load YAML configuration file"""
    config_file = Path(config_path)
    
    if not config_file.exists():
        logger.warning(f"Config file not found: {config_path}")
        return {}
    
    try:
        with open(config_file, 'r') as f:
            config = yaml.safe_load(f) or {}
        logger.info(f"Loaded configuration from {config_path}")
        return config
    except Exception as e:
        logger.error(f"Failed to load config: {e}")
        return {}


def get_config() -> JarvisConfig:
    """Get global JARVIS configuration"""
    if not hasattr(get_config, '_instance'):
        yaml_config = load_yaml_config()
        config = JarvisConfig()
        config._yaml_data = yaml_config
        get_config._instance = config
    
    return get_config._instance


def get_yaml_setting(path: str, default: Any = None) -> Any:
    """Get a setting from YAML config using dot notation
    
    Example: get_yaml_setting('jarvis.name') -> 'JARVIS'
    """
    config = get_config()
    keys = path.split('.')
    value = config._yaml_data
    
    for key in keys:
        if isinstance(value, dict):
            value = value.get(key)
            if value is None:
                return default
        else:
            return default
    
    return value


# Ensure data directory exists
def ensure_directories():
    """Create necessary directories"""
    config = get_config()
    
    directories = [
        Path(config.database.path).parent,
        Path("logs"),
        Path("data"),
        Path("agents/generated"),
    ]
    
    for directory in directories:
        directory.mkdir(parents=True, exist_ok=True)


ensure_directories()

