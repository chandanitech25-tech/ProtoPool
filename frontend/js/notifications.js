import {api} from "./api.js";
import {
    BOOKINGS_API,
    WAITLIST_API,
    formatDateTime,
    formatInr,
    highlightCurrentNav,
    initStudentNotificationBell,
    istTodayString,
    link,
    make,
    requireStudentSession,
    showToast,
    statusPill,
    wireSignOut
} from "./booking-shared.js";

const $ = sel => document.querySelector(sel);

let loadRevision = 0;

function showNotice(text, error = false) {
    const el = $("#notif-notice");
    el.textContent = text || "";
    el.className = error ? "notice error" : "notice";
}

function formatRemaining(seconds) {
    if (seconds <= 0) return "Expired";
    const hrs = Math.floor(seconds / 3600);
    const mins = Math.floor((seconds % 3600) / 60);
    if (hrs > 0) return `${hrs}h ${mins}m remaining`;
    return `${Math.max(1, mins)}m remaining`;
}

function renderWaitlistNotification(n) {
    const active = n.status === "NOTIFIED" && n.remainingSeconds > 0;
    const card = make("article", null, "notif-card" + (active ? " highlight" : ""));
    card.dataset.waitlistId = String(n.waitlistId);

    const copy = make("div", null, "booking-meta");
    const top = make("div", null, "booking-top");
    top.append(
        statusPill(active ? "NOTIFIED" : "EXPIRED"),
        make("span", active ? formatRemaining(n.remainingSeconds) : "Window closed", "booking-ref")
    );
    const heading = make("h3");
    heading.append(link(n.equipmentName, `/equipment.html?id=${encodeURIComponent(n.equipmentId)}`));

    copy.append(
        top,
        heading,
        make("p", `${n.startDate} → ${n.endDate} · Qty ${n.requestedQuantity} · Est. ${formatInr(n.estimatedTotalAmount)}`, "metadata"),
        make("p", `${n.message} Deadline: ${formatDateTime(n.expiresAt)}.`, "metadata")
    );

    const actions = make("div", null, "booking-actions");
    if (active && n.currentlyFulfillable) {
        const convertBtn = make("button", "Convert to Booking", "primary");
        convertBtn.type = "button";
        convertBtn.dataset.convertId = String(n.waitlistId);
        actions.append(convertBtn);
    }
    actions.append(link("Open My Waitlist", "/my-waitlist.html", "secondary"));

    card.append(copy, actions);
    return card;
}

function renderBookingUpdate(b) {
    const todayIst = istTodayString();
    const isOverdue = b.status === "ISSUED" && b.endDate < todayIst;
    const card = make("article", null, "notif-card" + (isOverdue ? " highlight" : ""));
    const copy = make("div", null, "booking-meta");
    const top = make("div", null, "booking-top");
    top.append(make("span", b.bookingReference, "booking-ref"), statusPill(b.status));
    if (isOverdue) {
        top.append(make("span", "OVERDUE RETURN", "badge badge-damaged"));
    }
    const heading = make("h3");
    heading.append(link(b.equipmentName, "/my-bookings.html"));

    copy.append(
        top,
        heading,
        make("p", `${b.startDate} → ${b.endDate} · Qty ${b.requestedQuantity} · ${formatInr(b.totalEstimatedAmount)}`, "metadata")
    );
    if (b.cancellationReason) {
        copy.append(make("p", `Reason: ${b.cancellationReason}`, "reason-note"));
    }

    const actions = make("div", null, "booking-actions");
    actions.append(link("View in My Bookings", "/my-bookings.html", "secondary"));
    card.append(copy, actions);
    return card;
}

async function loadNotifications({clearNotice = true} = {}) {
    const rev = ++loadRevision;
    const includeExpired = $("#include-expired").checked;
    const wlContainer = $("#waitlist-notifs");
    const bkContainer = $("#booking-updates");
    if (clearNotice) showNotice("");

    try {
        const [alerts, bookingsPage, overdueRes] = await Promise.all([
            api(`${WAITLIST_API}/notifications?includeExpired=${includeExpired}`),
            api(`${BOOKINGS_API}?size=6&sort=newest`),
            api(`${BOOKINGS_API}/overdue-summary`).catch(() => ({overdueCount: 0}))
        ]);
        if (rev !== loadRevision) return;

        if (clearNotice && Number(overdueRes?.overdueCount || 0) > 0) {
            showNotice(`Reminder: ${overdueRes.overdueCount} issued equipment rental(s) are overdue for return. Open My Bookings for your Return QR.`, true);
        }

        if (!alerts.length) {
            const empty = make("div", null, "empty-panel");
            empty.append(
                make("h3", "No active waitlist alerts"),
                make("p", "When an equipment slot opens for a FIFO waitlist entry you joined, your availability notification will appear here."),
                link("Browse Equipment", "/marketplace.html", "secondary")
            );
            wlContainer.replaceChildren(empty);
        } else {
            wlContainer.replaceChildren(...alerts.map(renderWaitlistNotification));
        }

        if (!bookingsPage.items.length) {
            bkContainer.replaceChildren(make("div", "No booking updates yet.", "empty-panel"));
        } else {
            bkContainer.replaceChildren(...bookingsPage.items.map(renderBookingUpdate));
        }
    } catch (error) {
        if (rev !== loadRevision) return;
        if (error.status === 401) {
            location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
            return;
        }
        showNotice(error.message, true);
    }
}

async function init() {
    highlightCurrentNav();
    const profile = await requireStudentSession();
    if (!profile) return;
    wireSignOut("#logout");

    if (profile.role !== "STUDENT") {
        const guard = $("#notif-role-guard");
        guard.hidden = false;
        guard.replaceChildren(
            make("h2", "Student workspace only"),
            make("p", "In-app waitlist availability alerts are for student accounts."),
            link("Go to Workspace", "/dashboard.html", "primary")
        );
        return;
    }

    $("#notif-view").hidden = false;
    await initStudentNotificationBell();

    $("#include-expired").addEventListener("change", () => loadNotifications());
    $("#refresh-notifs").addEventListener("click", () => loadNotifications());

    $("#waitlist-notifs").addEventListener("click", async e => {
        const btn = e.target.closest("button[data-convert-id]");
        if (!btn) return;
        const wlId = btn.dataset.convertId;
        btn.disabled = true;
        btn.textContent = "Converting…";
        try {
            const res = await api(`${WAITLIST_API}/${encodeURIComponent(wlId)}/convert`, "POST", {});
            showToast(`Converted to PENDING booking ${res.booking.bookingReference}.`);
            showNotice(`Created booking ${res.booking.bookingReference} (PENDING owner approval).`);
            await Promise.all([loadNotifications({clearNotice: false}), initStudentNotificationBell()]);
        } catch (error) {
            showToast(error.message, "error");
            showNotice(error.message, true);
            btn.disabled = false;
            btn.textContent = "Convert to Booking";
        }
    });

    await loadNotifications();
    setInterval(() => {
        if (document.visibilityState === "visible") loadNotifications({clearNotice: false});
    }, 60000);
}

init();
