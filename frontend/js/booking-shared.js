import {api} from "./api.js";

export const FALLBACK_IMAGE = "/assets/equipment-fallback.webp";
export const BOOKINGS_API = "/api/v1/bookings";
export const WAITLIST_API = "/api/v1/waitlist";

const inrFormatter = new Intl.NumberFormat("en-IN", {
    style: "currency",
    currency: "INR",
    minimumFractionDigits: 2,
    maximumFractionDigits: 2
});

export function formatInr(amount) {
    const value = Number(amount ?? 0);
    return inrFormatter.format(Number.isFinite(value) ? value : 0);
}

export function formatDateTime(iso) {
    if (!iso) return "—";
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return "—";
    return d.toLocaleString("en-IN", {
        timeZone: "Asia/Kolkata",
        dateStyle: "medium",
        timeStyle: "short"
    });
}

export function istTodayString() {
    return new Intl.DateTimeFormat("en-CA", {
        timeZone: "Asia/Kolkata",
        year: "numeric",
        month: "2-digit",
        day: "2-digit"
    }).format(new Date());
}

export function addDays(isoDate, days) {
    const [y, m, d] = isoDate.split("-").map(Number);
    const utc = new Date(Date.UTC(y, m - 1, d + days));
    return utc.toISOString().slice(0, 10);
}

export function diffDays(startIso, endIso) {
    if (!startIso || !endIso) return 0;
    const [sy, sm, sd] = startIso.split("-").map(Number);
    const [ey, em, ed] = endIso.split("-").map(Number);
    const s = Date.UTC(sy, sm - 1, sd);
    const e = Date.UTC(ey, em - 1, ed);
    return Math.round((e - s) / 86400000);
}

export function debounce(fn, delayMs = 250) {
    let timer = null;
    return (...args) => {
        clearTimeout(timer);
        timer = setTimeout(() => fn(...args), delayMs);
    };
}

export function make(tag, text, className) {
    const el = document.createElement(tag);
    if (text != null) el.textContent = text;
    if (className) el.className = className;
    return el;
}

export function link(text, href, className) {
    const el = make("a", text, className);
    el.href = href;
    return el;
}

export function actionButton(text, handler, className = "secondary") {
    const btn = make("button", text, className);
    btn.type = "button";
    btn.addEventListener("click", handler);
    return btn;
}

const BOOKING_STATUS_LABELS = {
    PENDING: "Pending approval",
    CONFIRMED: "Confirmed",
    REJECTED: "Rejected",
    CANCELLED: "Cancelled",
    EXPIRED: "Expired",
    ISSUED: "Issued",
    RETURNED: "Returned",
    WAITING: "Waiting in FIFO",
    NOTIFIED: "Action required · Notified",
    CONVERTED: "Converted to booking"
};

export function statusPill(status) {
    const label = BOOKING_STATUS_LABELS[status] || status;
    const cls = "status-pill " + String(status || "").toLowerCase();
    return make("span", label, cls);
}

export function resolveEquipmentImageUrl(equipmentId, imageKey) {
    if (!imageKey) return FALLBACK_IMAGE;
    const raw = String(imageKey).trim();
    if (!raw) return FALLBACK_IMAGE;
    if (raw.startsWith("sample-")) {
        return `/assets/samples/${encodeURIComponent(raw.slice(7))}.webp`;
    }
    if (raw.startsWith("/") || raw.startsWith("http://") || raw.startsWith("https://")) {
        return raw;
    }
    return `/api/v1/equipment/${encodeURIComponent(equipmentId)}/image`;
}

export function renderEquipmentImage(container, equipmentId, name, imageKey) {
    const img = make("img");
    const src = resolveEquipmentImageUrl(equipmentId, imageKey);
    const isFallback = src === FALLBACK_IMAGE;
    img.alt = isFallback ? `${name} illustration` : `${name} photo`;
    img.loading = "lazy";
    img.src = src;
    if (!isFallback) {
        img.addEventListener("error", () => {
            img.src = FALLBACK_IMAGE;
            img.alt = `${name} illustration`;
        }, {once: true});
    }
    container.replaceChildren(img);
}

let toastContainer = null;

export function showToast(message, type = "ok") {
    if (!toastContainer) {
        toastContainer = make("div", null, "toast-region");
        toastContainer.setAttribute("role", "status");
        toastContainer.setAttribute("aria-live", "polite");
        document.body.append(toastContainer);
    }
    const toast = make("div", message, "toast" + (type === "error" ? " error" : ""));
    toastContainer.append(toast);
    setTimeout(() => toast.remove(), 4500);
}

export function confirmDialog({
    title,
    message,
    confirmLabel = "Confirm",
    confirmClass = "primary",
    allowReason = false,
    reasonLabel = "Reason (optional)",
    reasonPlaceholder = "Add a brief note…"
}) {
    return new Promise(resolve => {
        const dialog = make("dialog", null, "pp-dialog");
        dialog.setAttribute("aria-labelledby", "pp-dlg-title");
        const h2 = make("h2", title);
        h2.id = "pp-dlg-title";
        const body = make("p", message, "intro");
        body.style.margin = ".75rem 0 0";
        dialog.append(h2, body);

        let textarea = null;
        if (allowReason) {
            const label = make("label", reasonLabel, "field");
            label.style.marginTop = "1rem";
            textarea = make("textarea");
            textarea.maxLength = 500;
            textarea.rows = 3;
            textarea.placeholder = reasonPlaceholder;
            label.append(textarea);
            dialog.append(label);
        }

        const actions = make("div", null, "dialog-actions");
        const cancelBtn = actionButton("Go back", () => finish(false), "secondary");
        const confirmBtn = actionButton(confirmLabel, () => finish(true), confirmClass);
        actions.append(cancelBtn, confirmBtn);
        dialog.append(actions);

        function finish(confirmed) {
            const reason = textarea ? textarea.value.trim() : "";
            dialog.close();
            dialog.remove();
            resolve({confirmed, reason});
        }

        dialog.addEventListener("cancel", e => {
            e.preventDefault();
            finish(false);
        });

        document.body.append(dialog);
        dialog.showModal();
    });
}

export async function requireStudentSession() {
    let session;
    try {
        session = await api("/api/v1/auth/session");
    } catch {
        location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
        return null;
    }
    if (!session?.authenticated) {
        location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
        return null;
    }
    const profile = await api("/api/v1/users/me");
    return profile;
}

export function wireSignOut(buttonSelector = "#logout") {
    const btn = document.querySelector(buttonSelector);
    if (!btn) return;
    btn.hidden = false;
    btn.addEventListener("click", async () => {
        btn.disabled = true;
        btn.textContent = "Signing out…";
        try {
            await api("/api/v1/auth/logout", "POST");
            location.replace("/login.html?signed-out");
        } catch (error) {
            btn.disabled = false;
            btn.textContent = "Sign out";
            showToast(error.message, "error");
        }
    });
}

export function highlightCurrentNav() {
    for (const a of document.querySelectorAll("nav a")) {
        if (a.pathname === location.pathname) {
            a.setAttribute("aria-current", "page");
        }
    }
}

export async function initStudentNotificationBell(navSelector = "header nav") {
    const nav = document.querySelector(navSelector);
    if (!nav) return;

    try {
        const session = await api("/api/v1/auth/session");
        if (!session?.authenticated) return;
        const me = await api("/api/v1/users/me");
        if (me.role !== "STUDENT") return;

        for (const el of document.querySelectorAll(".student-nav")) {
            el.hidden = false;
        }

        let bellLink = nav.querySelector("#nav-notifications-link");
        if (!bellLink) {
            bellLink = link("", "/notifications.html", "nav-bell");
            bellLink.id = "nav-notifications-link";
            const logoutBtn = nav.querySelector("#logout");
            nav.insertBefore(bellLink, logoutBtn || null);
        }

        const refreshBadge = async () => {
            if (document.visibilityState === "hidden") return;
            try {
                const items = await api(WAITLIST_API + "/notifications");
                const count = Array.isArray(items) ? items.length : 0;
                const badge = count > 0 ? make("span", String(count), "nav-badge") : null;
                bellLink.replaceChildren(document.createTextNode("🔔 Notifications"));
                if (badge) bellLink.append(badge);
                if (location.pathname === "/notifications.html") {
                    bellLink.setAttribute("aria-current", "page");
                }
            } catch {
                // Keep quiet if background refresh hits transient error
            }
        };

        await refreshBadge();
        setInterval(refreshBadge, 60000);
    } catch {
        // Ignore on public/unauthenticated loads
    }
}
