from __future__ import annotations

import re
from datetime import date
from typing import Any

import requests


_LOCATION = re.compile(
    r"\b(?:à|au|aux|pour|in)\s+"
    r"(?P<location>[\wÀ-ÿ][\wÀ-ÿ'’ .-]{0,59})",
    re.IGNORECASE,
)
_POLITE_ENDING = re.compile(
    r"\s+(?:s['’]il te plaît|s['’]il te plait|svp|stp|s'il vous plaît|s'il vous plait)$",
    re.IGNORECASE,
)
_CONDITIONS = {
    0: "ciel dégagé",
    1: "plutôt dégagé",
    2: "partiellement nuageux",
    3: "couvert",
    45: "brouillard",
    48: "brouillard givrant",
    51: "bruine légère",
    53: "bruine modérée",
    55: "bruine forte",
    56: "bruine verglaçante légère",
    57: "bruine verglaçante forte",
    61: "pluie légère",
    63: "pluie modérée",
    65: "forte pluie",
    66: "pluie verglaçante légère",
    67: "pluie verglaçante forte",
    71: "faibles chutes de neige",
    73: "chutes de neige modérées",
    75: "fortes chutes de neige",
    77: "grains de neige",
    80: "averses faibles",
    81: "averses modérées",
    82: "fortes averses",
    85: "averses de neige faibles",
    86: "fortes averses de neige",
    95: "orage",
    96: "orage avec grêle faible",
    99: "orage avec forte grêle",
}


class WeatherUnavailableError(RuntimeError):
    pass


def extract_location(message: str) -> str | None:
    matches = list(_LOCATION.finditer(message))
    if not matches:
        return None
    location = _POLITE_ENDING.sub(
        "", matches[-1].group("location")
    ).strip(" .,!?:;")
    location = re.split(
        r"\b(?:à|au|aux|pour|in)\s+", location, flags=re.IGNORECASE
    )[-1].strip(" .,!?:;")
    location = re.sub(r"^(?:la ville de|la ville d['’])\s*", "", location, flags=re.I)
    location = re.sub(
        r"\s+(?:demain|aujourd['’]hui|tomorrow|today)\b.*$",
        "",
        location,
        flags=re.IGNORECASE,
    )
    return location or None


def tomorrow_forecast(location: str) -> str:
    try:
        geocoding = requests.get(
            "https://geocoding-api.open-meteo.com/v1/search",
            params={"name": location, "count": 1, "language": "fr", "format": "json"},
            timeout=8,
        )
        geocoding.raise_for_status()
        places = geocoding.json().get("results") or []
        if not places:
            raise WeatherUnavailableError(f"Je ne trouve pas la ville « {location} ».")
        place: dict[str, Any] = places[0]
        latitude = float(place["latitude"])
        longitude = float(place["longitude"])
        forecast = requests.get(
            "https://api.open-meteo.com/v1/forecast",
            params={
                "latitude": latitude,
                "longitude": longitude,
                "daily": (
                    "temperature_2m_max,temperature_2m_min,"
                    "precipitation_probability_max,weather_code"
                ),
                "forecast_days": 3,
                "timezone": "auto",
            },
            timeout=8,
        )
        forecast.raise_for_status()
        daily = forecast.json()["daily"]
        if len(daily["time"]) < 2:
            raise WeatherUnavailableError("La prévision de demain n’est pas disponible.")
        date.fromisoformat(daily["time"][1])
        high = float(daily["temperature_2m_max"][1])
        low = float(daily["temperature_2m_min"][1])
        chance = daily["precipitation_probability_max"][1]
        code = int(daily["weather_code"][1])
    except WeatherUnavailableError:
        raise
    except (requests.RequestException, KeyError, IndexError, TypeError, ValueError) as exc:
        raise WeatherUnavailableError(
            "Le service météo est momentanément indisponible; je n’ai pas de prévision vérifiée."
        ) from exc

    city = str(place.get("name") or location)
    region = str(place.get("admin1") or "")
    country = str(place.get("country") or "")
    place_label = ", ".join(part for part in (city, region, country) if part)
    condition = _CONDITIONS.get(code, "conditions inconnues")
    rain = (
        f", risque de précipitations jusqu’à {int(chance)} %"
        if chance is not None
        else ""
    )
    return (
        f"Demain à {place_label} : {condition}, "
        f"{low:g} à {high:g} °C{rain}."
    )
