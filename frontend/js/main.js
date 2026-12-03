import { fetchSystemHealth, pingBackend } from "./api.js";

const elements = {
    heroDot: document.getElementById("hero-status-dot"),
    heroLabel: document.getElementById("hero-status-label"),
    apiBadge: document.getElementById("api-badge"),
    appStatus: document.getElementById("diag-app-status"),
    javaVersion: document.getElementById("diag-java-version"),
    profile: document.getElementById("diag-profile"),
    dbEngine: document.getElementById("diag-db-engine"),
    latency: document.getElementById("diag-latency"),
    dbDetail: document.getElementById("diag-db-detail"),
    jsonPreview: document.getElementById("json-preview"),
    refreshBtn: document.getElementById("refresh-health-btn"),
    headerCheckBtn: document.getElementById("header-check-btn"),
    pingBtn: document.getElementById("ping-btn"),
    navToggle: document.querySelector(".nav-toggle"),
    primaryNav: document.getElementById("primary-nav"),
    filterButtons: document.querySelectorAll(".filter-btn"),
    moduleCards: document.querySelectorAll(".module-card")
};

function setStatusBadge(state, text) {
    elements.apiBadge.className = "badge";
    elements.heroDot.className = "status-dot";

    if (state === "up") {
        elements.apiBadge.classList.add("badge-up");
        elements.heroDot.classList.add("is-up");
    } else if (state === "down") {
        elements.apiBadge.classList.add("badge-down");
        elements.heroDot.classList.add("is-down");
    } else {
        elements.apiBadge.classList.add("badge-pending");
    }
    elements.apiBadge.textContent = text;
}

async function runHealthCheck() {
    setStatusBadge("pending", "CHECKING");
    elements.heroLabel.textContent = "Querying /api/v1/health...";

    try {
        const result = await fetchSystemHealth();
        const data = result.payload?.data;

        elements.latency.textContent = `${result.latencyMs} ms`;
        elements.jsonPreview.textContent = JSON.stringify(result.payload, null, 2);

        if (data) {
            const isHealthy = data.status === "UP" && data.database?.connected;
            setStatusBadge(isHealthy ? "up" : "down", data.status || "UNKNOWN");
            elements.heroLabel.textContent = isHealthy
                ? `Backend online (${data.activeProfile} profile)`
                : "Backend reachable — database degraded";
            elements.appStatus.textContent = `${data.status} (HTTP ${result.httpStatus})`;
            elements.javaVersion.textContent = `Java ${data.javaVersion}`;
            elements.profile.textContent = data.activeProfile;
            elements.dbEngine.textContent = data.database
                ? `${data.database.engine} ${data.database.productVersion}`
                : "Unknown";
            elements.dbDetail.textContent = data.database?.detail || result.payload.message;
        } else {
            setStatusBadge("down", `HTTP ${result.httpStatus}`);
            elements.heroLabel.textContent = "Unexpected API response format";
        }
    } catch (error) {
        setStatusBadge("down", "OFFLINE");
        elements.heroLabel.textContent = "Backend unreachable on current origin";
        elements.appStatus.textContent = "Unreachable";
        elements.dbDetail.textContent = `Request failed: ${error.message}`;
        elements.jsonPreview.textContent = JSON.stringify(
            { error: error.message },
            null,
            2
        );
    }
}

async function runPingCheck() {
    elements.dbDetail.textContent = "Sending lightweight ping to /api/v1/health/ping...";
    try {
        const result = await pingBackend();
        elements.latency.textContent = `${result.latencyMs} ms`;
        elements.dbDetail.textContent = `Ping succeeded in ${result.latencyMs} ms (${result.payload?.message || "pong"}).`;
        elements.jsonPreview.textContent = JSON.stringify(result.payload, null, 2);
    } catch (error) {
        elements.dbDetail.textContent = `Ping failed: ${error.message}`;
    }
}

function initModuleFilters() {
    elements.filterButtons.forEach((button) => {
        button.addEventListener("click", () => {
            const filter = button.dataset.filter;
            elements.filterButtons.forEach((btn) => btn.classList.remove("active"));
            button.classList.add("active");

            elements.moduleCards.forEach((card) => {
                const matches = filter === "all" || card.dataset.state === filter;
                card.classList.toggle("is-hidden", !matches);
            });
        });
    });
}

function initMobileNav() {
    if (!elements.navToggle || !elements.primaryNav) {
        return;
    }
    elements.navToggle.addEventListener("click", () => {
        const expanded = elements.navToggle.getAttribute("aria-expanded") === "true";
        elements.navToggle.setAttribute("aria-expanded", String(!expanded));
        elements.primaryNav.classList.toggle("is-open", !expanded);
    });
}

function bindActions() {
    elements.refreshBtn?.addEventListener("click", runHealthCheck);
    elements.headerCheckBtn?.addEventListener("click", () => {
        document.getElementById("system-diagnostics")?.scrollIntoView({ behavior: "smooth" });
        runHealthCheck();
    });
    elements.pingBtn?.addEventListener("click", runPingCheck);
}

initMobileNav();
initModuleFilters();
bindActions();
runHealthCheck();
