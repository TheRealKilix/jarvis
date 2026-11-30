from __future__ import annotations

from types import SimpleNamespace

import pytest
import requests

from app.weather import WeatherUnavailableError, extract_location, tomorrow_forecast


def test_extract_location_removes_polite_ending():
    assert extract_location("Météo de demain à Montréal s'il te plaît") == "Montréal"
    assert extract_location("Quelle météo demain ?") is None


def test_tomorrow_forecast_geocodes_and_formats_live_data(monkeypatch):
    calls = []
    responses = [
        {
            "results": [{
                "name": "Lyon",
                "admin1": "Auvergne-Rhône-Alpes",
                "country": "France",
                "latitude": 45.75,
                "longitude": 4.85,
            }]
        },
        {
            "daily": {
                "time": ["2026-11-30", "2026-12-01"],
                "temperature_2m_max": [12, 17.4],
                "temperature_2m_min": [5, 8.2],
                "precipitation_probability_max": [10, 25],
                "weather_code": [2, 1],
            }
        },
    ]

    def get(url, *, params, timeout):
        calls.append((url, params, timeout))
        return SimpleNamespace(
            json=lambda: responses.pop(0),
            raise_for_status=lambda: None,
        )

    monkeypatch.setattr("app.weather.requests.get", get)

    result = tomorrow_forecast("Lyon")

    assert result == (
        "Demain à Lyon, Auvergne-Rhône-Alpes, France : plutôt dégagé, "
        "8.2 à 17.4 °C, risque de précipitations jusqu’à 25 %."
    )
    assert len(calls) == 2
    assert calls[0][1]["name"] == "Lyon"
    assert calls[1][1]["latitude"] == 45.75
    assert all(call[2] == 8 for call in calls)


def test_tomorrow_forecast_reports_missing_city_without_fake_values(monkeypatch):
    monkeypatch.setattr(
        "app.weather.requests.get",
        lambda *args, **kwargs: SimpleNamespace(
            json=lambda: {}, raise_for_status=lambda: None
        ),
    )

    with pytest.raises(WeatherUnavailableError, match="ne trouve pas la ville"):
        tomorrow_forecast("Atlantis")


def test_tomorrow_forecast_reports_network_failure(monkeypatch):
    def fail(*args, **kwargs):
        raise requests.Timeout("timeout")

    monkeypatch.setattr("app.weather.requests.get", fail)

    with pytest.raises(WeatherUnavailableError, match="momentanément indisponible"):
        tomorrow_forecast("Lyon")
