"""Pure-Python HTTP request dispatcher shared by Vercel's Flask analytics entrypoint."""
from __future__ import annotations

import json
from typing import Any

import protopool_analytics as analytics


def _json_response(status: int, body: dict[str, Any]) -> tuple[int, dict[str, str], bytes]:
    encoded = json.dumps(body, allow_nan=False).encode("utf-8")
    return status, {"Content-Type": "application/json; charset=utf-8"}, encoded


def dispatch_request(method: str, path: str, body: bytes | None = None) -> tuple[int, dict[str, str], bytes]:
    """Dispatches internal analytics HTTP calls to protopool_analytics without framework lock-in."""
    normalized_method = (method or "GET").upper()
    normalized_path = (path or "/").split("?", 1)[0].rstrip("/") or "/"

    if normalized_path in ("/", "/health") and normalized_method == "GET":
        return _json_response(200, {"status": "ok", "service": "protopool-analytics"})

    if normalized_path in ("/", "/analyze") and normalized_method == "POST":
        raw_bytes = body or b""
        if not raw_bytes.strip():
            return _json_response(400, {"error": "Request body must contain a JSON object"})
        try:
            payload = json.loads(raw_bytes.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            return _json_response(400, {"error": "Malformed JSON payload"})

        if not isinstance(payload, dict):
            return _json_response(400, {"error": "Analytics payload must be a JSON object"})

        report = analytics.analyze_payload(payload)
        return _json_response(200, report)

    if normalized_path in ("/", "/health", "/analyze"):
        return _json_response(405, {"error": f"Method {normalized_method} not allowed for {normalized_path}"})

    return _json_response(404, {"error": f"Unknown analytics route: {normalized_path}"})
