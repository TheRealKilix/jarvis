from __future__ import annotations

import logging
import os
import platform
import time
from pathlib import Path

import psutil

logger = logging.getLogger("jarvis.system_stats")


class SystemStats:
    @staticmethod
    def _gpu_stats() -> dict[str, float | str | None]:
        try:
            import pynvml
        except ImportError:
            return {
                "gpu_name": None,
                "gpu_percent": None,
                "vram_used_gb": None,
                "vram_total_gb": None,
                "gpu_temperature_c": None,
            }

        initialized = False
        try:
            pynvml.nvmlInit()
            initialized = True
            if pynvml.nvmlDeviceGetCount() < 1:
                return {
                    "gpu_name": None,
                    "gpu_percent": None,
                    "vram_used_gb": None,
                    "vram_total_gb": None,
                    "gpu_temperature_c": None,
                }
            handle = pynvml.nvmlDeviceGetHandleByIndex(0)
            memory = pynvml.nvmlDeviceGetMemoryInfo(handle)
            name = pynvml.nvmlDeviceGetName(handle)
            if isinstance(name, bytes):
                name = name.decode("utf-8", errors="replace")
            return {
                "gpu_name": str(name),
                "gpu_percent": float(pynvml.nvmlDeviceGetUtilizationRates(handle).gpu),
                "vram_used_gb": round(memory.used / 1024**3, 2),
                "vram_total_gb": round(memory.total / 1024**3, 2),
                "gpu_temperature_c": float(
                    pynvml.nvmlDeviceGetTemperature(handle, pynvml.NVML_TEMPERATURE_GPU)
                ),
            }
        except (OSError, pynvml.NVMLError) as exc:
            logger.info("NVIDIA GPU telemetry is unavailable: %s", exc)
            return {
                "gpu_name": None,
                "gpu_percent": None,
                "vram_used_gb": None,
                "vram_total_gb": None,
                "gpu_temperature_c": None,
            }
        finally:
            if initialized:
                try:
                    pynvml.nvmlShutdown()
                except pynvml.NVMLError as exc:
                    logger.debug("Unable to shut down NVIDIA telemetry: %s", exc)

    @classmethod
    def fetch(cls) -> dict[str, float | int | str | None]:
        memory = psutil.virtual_memory()
        return {
            "cpu_percent": float(psutil.cpu_percent(interval=None)),
            "ram_percent": float(memory.percent),
            "ram_used_gb": round(memory.used / 1024**3, 2),
            "ram_total_gb": round(memory.total / 1024**3, 2),
            **cls._gpu_stats(),
        }

    @staticmethod
    def server_details() -> dict[str, float | int | str]:
        root = Path.home().anchor or os.path.abspath(os.sep)
        disk = psutil.disk_usage(root)
        process = psutil.Process()
        return {
            "hostname": platform.node(),
            "operating_system": f"{platform.system()} {platform.release()}",
            "cpu_logical_cores": psutil.cpu_count(logical=True) or 0,
            "uptime_seconds": max(0, int(time.time() - psutil.boot_time())),
            "jarvis_uptime_seconds": max(0, int(time.time() - process.create_time())),
            "disk_percent": float(disk.percent),
            "disk_used_gb": round(disk.used / 1024**3, 2),
            "disk_total_gb": round(disk.total / 1024**3, 2),
        }
