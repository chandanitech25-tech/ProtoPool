/**
 * ProtoPool Frontend API Client
 * Uses same-origin relative URLs by default so Spring Boot static serving works
 * seamlessly, while remaining configurable if hosted separately.
 */

const DEFAULT_TIMEOUT_MS = 5000;

async function requestJson(path, options = {}) {
    const controller = new AbortController();
    const externalSignal = options.signal;
    const onExternalAbort = () => controller.abort();
    if (externalSignal) {
        if (externalSignal.aborted) {
            controller.abort();
        } else {
            externalSignal.addEventListener("abort", onExternalAbort, {once: true});
        }
    }
    const timer = setTimeout(() => controller.abort(), DEFAULT_TIMEOUT_MS);
    const startTime = performance.now();

    try {
        const response = await fetch(path, {
            ...options,
            credentials: "same-origin",
            cache: "no-store",
            headers: {
                Accept: "application/json",
                ...(options.headers || {})
            },
            signal: controller.signal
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
        if (externalSignal) {
            externalSignal.removeEventListener("abort", onExternalAbort);
        }
    }
}

export function fetchSystemHealth() {
    return requestJson("/api/v1/health");
}

export function pingBackend() {
    return requestJson("/api/v1/health/ping");
}

export const ME = "/api/v1/users/me";
export const HISTORY = ME + "/verification-requests";
export const QUEUE = "/api/v1/admin/verification-requests";

export class ApiError extends Error {
    constructor(status, message) {
        super(message);
        this.status = status;
    }
}

// Spring's SPA handler expects the raw CSRF cookie in the header.
// The token in the JSON response is masked for form parameters.
async function csrfHeader() {
    const readCookie = () => document.cookie.split("; ").find(item => item.startsWith("XSRF-TOKEN="));
    let cookie = readCookie();
    if (!cookie) {
        const result = await requestJson("/api/v1/auth/csrf");
        if (result.ok) cookie = readCookie();
    }
    if (!cookie) throw new ApiError(403, "Enable cookies and refresh the page to continue.");
    return {"X-XSRF-TOKEN": decodeURIComponent(cookie.slice("XSRF-TOKEN=".length))};
}

export async function api(path, method = "GET", body, options = {}) {
    try {
        const headers = method === "GET" ? {} : await csrfHeader();
        const multipart = body instanceof FormData;
        if (body !== undefined && !multipart) headers["Content-Type"] = "application/json";
        const {ok, httpStatus, payload} = await requestJson(path, {
            method,
            headers,
            body: multipart ? body : JSON.stringify(body),
            signal: options.signal
        });
        if (!ok || !payload.success) {
            if (httpStatus === 401 && document.body.dataset.workspace) {
                location.replace("/login.html?session=expired");
            }
            const details = httpStatus === 400 && payload.data ? Object.values(payload.data).join(" ") : "";
            throw new ApiError(httpStatus, details || payload.message || "The request could not be completed.");
        }
        return payload.data;
    } catch (error) {
        if (error.name === "AbortError" && options.signal?.aborted) throw error;
        if (error instanceof ApiError) throw error;
        throw new ApiError(0, "Connection interrupted. Refresh to check the latest state before trying again.");
    }
}
