"""Vercel Python (Flask) internal analytics HTTP service entrypoint (`main:app`)."""
from __future__ import annotations

from flask import Flask, Response, request

from http_handler import dispatch_request

app = Flask(__name__)


@app.get("/")
@app.get("/health")
def health() -> Response:
    """Returns service health for internal verification."""
    status, headers, payload = dispatch_request("GET", request.path)
    return Response(payload, status=status, headers=headers)


@app.post("/")
@app.post("/analyze")
def analyze() -> Response:
    """Computes owner operational analytics and demand forecasts from posted JSON."""
    status, headers, payload = dispatch_request("POST", request.path, request.get_data())
    return Response(payload, status=status, headers=headers)
