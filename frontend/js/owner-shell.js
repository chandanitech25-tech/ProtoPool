import {api, ME} from "./api.js";

export const $ = selector => document.querySelector(selector);
export const $$ = selector => Array.from(document.querySelectorAll(selector));

export const inr = new Intl.NumberFormat("en-IN", {
    style: "currency",
    currency: "INR",
    minimumFractionDigits: 2,
    maximumFractionDigits: 2
});

export function el(tag, text, className) {
    const node = document.createElement(tag);
    if (text !== undefined && text !== null) node.textContent = text;
    if (className) node.className = className;
    return node;
}

export function formatDateTime(iso) {
    if (!iso) return "—";
    const date = new Date(iso);
    return Number.isNaN(date.getTime())
        ? String(iso)
        : date.toLocaleString("en-IN", {dateStyle: "medium", timeStyle: "short"});
}

export function toast(text, error = false) {
    let region = $("#toast-region");
    if (!region) {
        region = el("div", null, "toast-region");
        region.id = "toast-region";
        region.setAttribute("role", "status");
        region.setAttribute("aria-live", "polite");
        document.body.append(region);
    }
    const item = el("div", text, error ? "toast error" : "toast");
    region.append(item);
    setTimeout(() => item.remove(), 4800);
}

export function setBannerNotice(text, error = false) {
    const notice = $("#notice");
    if (!notice) return;
    notice.classList.toggle("error", error);
    notice.textContent = text || "";
}

export function clearConflictBanner() {
    const banner = $("#conflict-banner");
    if (banner) {
        banner.hidden = true;
        banner.replaceChildren();
    }
}

export function showConflictBanner(messageText, onReload) {
    const banner = $("#conflict-banner");
    if (!banner) return;
    banner.replaceChildren();
    banner.hidden = false;
    const msgWrap = el("div");
    msgWrap.append(
        el("strong", "Concurrent update conflict (409)"),
        el("p", messageText || "This record changed in another session. Reload the latest state before submitting again.")
    );
    const reloadBtn = el("button", "Reload latest state", "secondary btn-sm");
    reloadBtn.type = "button";
    reloadBtn.addEventListener("click", async () => {
        reloadBtn.disabled = true;
        reloadBtn.textContent = "Reloading…";
        try {
            clearConflictBanner();
            await onReload();
            toast("Reloaded latest server state.");
        } finally {
            reloadBtn.disabled = false;
            reloadBtn.textContent = "Reload latest state";
        }
    });
    banner.append(msgWrap, reloadBtn);
}

export function bindModalControls(dialog) {
    const closeBtn = dialog.querySelector("[data-close-modal]");
    if (closeBtn) {
        closeBtn.addEventListener("click", () => dialog.close());
    }
    dialog.addEventListener("click", event => {
        if (event.target === dialog) dialog.close();
    });
}

export function openModal(dialog, opener = document.activeElement) {
    if (opener && opener instanceof HTMLElement) {
        dialog._returnFocus = opener;
    }
    dialog.showModal();
    const firstInput = dialog.querySelector("input:not([disabled]), select:not([disabled]), textarea:not([disabled]), button:not([data-close-modal])");
    if (firstInput) firstInput.focus();
}

export function wireModalReturnFocus(dialog) {
    dialog.addEventListener("close", () => {
        if (dialog._returnFocus && typeof dialog._returnFocus.focus === "function") {
            dialog._returnFocus.focus();
        }
    });
}

const SIDEBAR_ITEMS = [
    {id: "overview", label: "Inventory Overview", href: "/inventory.html#overview"},
    {id: "equipment", label: "My Equipment", href: "/my-equipment.html"},
    {id: "stock", label: "Inventory Management", href: "/inventory.html#stock"},
    {id: "assets", label: "Individual Assets", href: "/inventory.html#assets"},
    {id: "maintenance", label: "Maintenance Center", href: "/maintenance.html"},
    {id: "owner-bookings", label: "Booking Requests", href: "/owner-bookings.html#requests"},
    {id: "owner-calendar", label: "Reservation Calendar", href: "/owner-bookings.html#calendar"},
    {id: "owner-handover", label: "Equipment Handover", href: "/owner-handover.html"},
    {id: "owner-waitlist", label: "Waitlist Management", href: "/owner-waitlist.html"},
    {id: "asset-tracking", label: "Asset Tracking", href: "/asset-tracking.html"},
    {id: "owner-analytics", label: "Analytics & Forecasting", href: "/analytics.html"},
    {id: "movements", label: "Movement History", href: "/inventory.html#movements"},
    {id: "reports", label: "Reports & Low Stock", href: "/inventory.html#reports"},
    {id: "profile", label: "Profile", href: "/profile.html"}
];

export function renderSidebar(activeId, profile) {
    const sidebar = $("#saas-sidebar");
    if (!sidebar) return;
    sidebar.replaceChildren();

    const brand = el("div", null, "sidebar-brand");
    brand.append(
        el("p", profile.role === "CLUB_ADMIN" ? "Club custodian" : "Owner workspace", "kicker"),
        el("strong", profile.institutionName || profile.fullName)
    );

    const nav = el("nav", null, "sidebar-nav");
    nav.setAttribute("aria-label", "Owner operations");
    for (const item of SIDEBAR_ITEMS) {
        const link = el("a", item.label, "sidebar-link");
        link.href = item.href;
        link.dataset.section = item.id;
        if (item.id === activeId) {
            link.setAttribute("aria-current", "page");
        }
        nav.append(link);
    }

    sidebar.append(brand, nav);

    const mobileToggle = $("#mobile-menu-toggle");
    if (mobileToggle && !mobileToggle._bound) {
        mobileToggle._bound = true;
        mobileToggle.addEventListener("click", () => {
            const expanded = sidebar.classList.toggle("open");
            mobileToggle.setAttribute("aria-expanded", String(expanded));
        });
    }
}

export function setSidebarActive(sectionId) {
    for (const link of $$("#saas-sidebar .sidebar-link")) {
        if (link.dataset.section === sectionId) {
            link.setAttribute("aria-current", "page");
        } else {
            link.removeAttribute("aria-current");
        }
    }
}

export async function initVerifiedOwnerWorkspace(activeSection, onReady) {
    const loading = $("#loading");
    const restricted = $("#restricted");
    const shell = $("#workspace-shell");
    const retryBtn = $("#retry");

    const signOutBtn = $("#logout");
    if (signOutBtn) {
        signOutBtn.addEventListener("click", async () => {
            signOutBtn.disabled = true;
            signOutBtn.textContent = "Signing out…";
            try {
                await api("/api/v1/auth/logout", "POST");
                location.replace("/login.html?signed-out");
            } catch (error) {
                signOutBtn.disabled = false;
                signOutBtn.textContent = "Sign out";
                toast(error.message, true);
            }
        });
    }

    if (retryBtn) {
        retryBtn.addEventListener("click", () => location.reload());
    }

    try {
        const dashboard = await api(ME + "/dashboard");
        const profile = dashboard.profile;
        const isCustodian = profile.role === "OWNER" || profile.role === "CLUB_ADMIN";
        const isVerifiedActive = isCustodian
            && dashboard.privilegedFeaturesEnabled
            && profile.verificationStatus === "VERIFIED"
            && profile.accountStatus === "ACTIVE";

        if (signOutBtn) signOutBtn.hidden = false;

        if (!isVerifiedActive) {
            if (restricted) {
                restricted.hidden = false;
                const verifyLink = $("#restricted-verify");
                if (verifyLink) verifyLink.hidden = !isCustodian;
            }
            return;
        }

        for (const link of $$(".custodian-nav")) {
            link.hidden = false;
        }
        renderSidebar(activeSection, profile);
        if (shell) shell.hidden = false;
        await onReady(profile);
    } catch (error) {
        setBannerNotice(error.message, true);
        if (retryBtn) retryBtn.hidden = false;
    } finally {
        if (loading) loading.hidden = true;
    }
}

export function statusBadge(status) {
    const normalized = String(status || "").toLowerCase();
    return el("span", String(status || "").replaceAll("_", " "), "badge badge-" + normalized);
}
