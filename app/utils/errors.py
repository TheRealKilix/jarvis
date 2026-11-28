"""
Custom exceptions for JARVIS
"""


class JarvisException(Exception):
    """Base exception for all JARVIS errors"""
    pass


class ConfigurationError(JarvisException):
    """Configuration loading or validation error"""
    pass


class ModelError(JarvisException):
    """LLM model connection or execution error"""
    pass


class OllamaError(ModelError):
    """Ollama-specific error"""
    pass


class OllamaNotAvailableError(OllamaError):
    """Ollama is not running or not accessible"""
    pass


class ModelNotFoundError(OllamaError):
    """Requested model not found in Ollama"""
    pass


class ToolError(JarvisException):
    """Tool execution error"""
    pass


class ToolNotFoundError(ToolError):
    """Tool not registered"""
    pass


class PermissionDeniedError(JarvisException):
    """Operation not permitted"""
    pass


class AgentError(JarvisException):
    """Agent execution error"""
    pass


class AgentNotFoundError(AgentError):
    """Agent not found"""
    pass


class AgentExecutionError(AgentError):
    """Agent failed during execution"""
    pass


class ValidationError(JarvisException):
    """Input validation error"""
    pass


class TimeoutError(JarvisException):
    """Operation timeout"""
    pass


class DatabaseError(JarvisException):
    """Database operation error"""
    pass


class MemoryError(JarvisException):
    """Memory system error"""
    pass


class SecurityError(JarvisException):
    """Security violation detected"""
    pass


class PromptInjectionError(SecurityError):
    """Potential prompt injection detected"""
    pass

