/**
 * ProtoPool Frontend API Client
 * Uses same-origin relative URLs by default so Spring Boot static serving works
 * seamlessly, while remaining configurable if hosted separately.
 */

const DEFAULT_TIMEOUT_MS = 5000;

async function requestJson(path, options = {}) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), DEFAULT_TIMEOUT_MS);
    const startTime = performance.now();

    try {
        const response = await fetch(path, {
            headers: {
                Accept: "application/json",
                ...(options.headers || {})
            },
            signal: controller.signal,
            ...options
        });

        const latencyMs = Math.round(performance.now() - startTime);
        const payload = await response.json();

        return {
            ok: response.ok,
            httpStatus: response.status,
            latencyMs,
            payload
        };
    } finally {
        clearTimeout(timer);
    }
}

export function fetchSystemHealth() {
    return requestJson("/api/v1/health");
}

export function pingBackend() {
    return requestJson("/api/v1/health/ping");
}
