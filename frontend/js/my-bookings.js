import {api} from "./api.js";
import {
    BOOKINGS_API,
    actionButton,
    confirmDialog,
    formatDateTime,
    formatInr,
    highlightCurrentNav,
    initStudentNotificationBell,
    istTodayString,
    link,
    make,
    renderEquipmentImage,
    requireStudentSession,
    showToast,
    statusPill,
    wireSignOut
} from "./booking-shared.js";

const $ = sel => document.querySelector(sel);

const state = {
    page: 0,
    size: 8,
    q: "",
    status: "",
    startDateFrom: "",
    endDateTo: "",
    sort: "newest"
};

let loadRevision = 0;

function showNotice(text, error = false) {
    const el = $("#bookings-notice");
    el.textContent = text || "";
    el.className = error ? "notice error" : "notice";
}

function canStudentCancel(booking, todayIst) {
    if (booking.status === "PENDING") return true;
    if (booking.status === "CONFIRMED") return booking.startDate > todayIst;
    return false;
}

function openBookingDetailModal(b) {
    const dialog = make("dialog", null, "pp-dialog");
    dialog.setAttribute("aria-labelledby", "bk-dlg-title");

    const title = make("h2", `${b.equipmentName} · ${b.bookingReference}`);
    title.id = "bk-dlg-title";
    const badgeRow = make("div", null, "booking-top");
    badgeRow.style.margin = ".75rem 0";
    badgeRow.append(statusPill(b.status), make("span", `Quantity: ${b.requestedQuantity} (${b.rentalDays} days)`, "metadata"));

    const dl = make("dl");
    const addFact = (label, value) => {
        const row = make("div", null, "fact");
        row.append(make("dt", label), make("dd", value));
        dl.append(row);
    };
    addFact("Pickup date (inclusive)", b.startDate);
    addFact("Return date (exclusive)", b.endDate);
    addFact("Owner", b.ownerName);
    addFact("Location", b.equipmentLocation || "Campus lab");
    addFact("Daily rate snapshot", formatInr(b.dailyRateSnapshot));
    addFact("Rental subtotal", formatInr(b.rentalSubtotal));
    addFact("Refundable deposit", formatInr(b.refundableDepositSnapshot));
    addFact("Total estimated amount", formatInr(b.totalEstimatedAmount));
    addFact("Requested at", formatDateTime(b.requestedAt));
    if (b.approvedAt) addFact("Approved at", formatDateTime(b.approvedAt));
    if (b.expiresAt) addFact("Approval deadline", formatDateTime(b.expiresAt));
    if (b.purposeNotes) addFact("Purpose notes", b.purposeNotes);
    if (b.cancellationReason) addFact("Decision / Cancellation reason", b.cancellationReason);

    const actions = make("div", null, "dialog-actions");
    actions.append(
        link("View Equipment", `/equipment.html?id=${encodeURIComponent(b.equipmentId)}`, "secondary"),
        actionButton("Close", () => {
            dialog.close();
            dialog.remove();
        }, "primary")
    );
    dialog.append(title, badgeRow, dl, actions);
    dialog.addEventListener("cancel", e => {
        e.preventDefault();
        dialog.close();
        dialog.remove();
    });
    document.body.append(dialog);
    dialog.showModal();
}

function buildBookingCard(b, todayIst) {
    const card = make("article", null, "booking-item-card");
    card.dataset.bookingId = String(b.id);
    card.dataset.bookingVersion = String(b.version);

    const thumb = make("div", null, "booking-thumb");
    renderEquipmentImage(thumb, b.equipmentId, b.equipmentName, b.imageKey);

    const meta = make("div", null, "booking-meta");
    const top = make("div", null, "booking-top");
    top.append(make("span", b.bookingReference, "booking-ref"), statusPill(b.status));
    const titleLink = link(b.equipmentName, `/equipment.html?id=${encodeURIComponent(b.equipmentId)}`);
    const heading = make("h3");
    heading.append(titleLink);

    const datesLine = make(
        "p",
        `${b.startDate} → ${b.endDate} (${b.rentalDays} days) · Qty ${b.requestedQuantity} · Total ${formatInr(b.totalEstimatedAmount)}`,
        "metadata"
    );
    const createdLine = make("p", `Requested ${formatDateTime(b.requestedAt)} · Owner: ${b.ownerName}`, "metadata");
    meta.append(top, heading, datesLine, createdLine);

    if (b.status === "PENDING") {
        meta.append(make("p", "Pending owner approval — reservation is not confirmed until approved.", "metadata"));
    }
    if (b.cancellationReason) {
        meta.append(make("p", `Reason: ${b.cancellationReason}`, "reason-note"));
    }

    const actions = make("div", null, "booking-card-actions");
    const detailBtn = make("button", "View details", "secondary");
    detailBtn.type = "button";
    detailBtn.dataset.action = "detail";
    actions.append(detailBtn);

    if (canStudentCancel(b, todayIst)) {
        const cancelBtn = make("button", "Cancel booking", "quiet");
        cancelBtn.type = "button";
        cancelBtn.dataset.action = "cancel";
        actions.append(cancelBtn);
    }

    card.append(thumb, meta, actions);
    return card;
}

async function loadSummaryCounts() {
    const [allRes, pendRes, confRes, cancRes, retRes] = await Promise.all([
        api(BOOKINGS_API + "?size=1"),
        api(BOOKINGS_API + "?status=PENDING&size=1"),
        api(BOOKINGS_API + "?status=CONFIRMED&size=1"),
        api(BOOKINGS_API + "?status=CANCELLED&size=1"),
        api(BOOKINGS_API + "?status=RETURNED&size=1")
    ]);
    $("#kpi-total").textContent = String(allRes.totalElements || 0);
    $("#kpi-pending").textContent = String(pendRes.totalElements || 0);
    $("#kpi-confirmed").textContent = String(confRes.totalElements || 0);
    $("#kpi-cancelled").textContent = String(cancRes.totalElements || 0);
    $("#kpi-returned").textContent = String(retRes.totalElements || 0);
}

async function loadBookings() {
    const rev = ++loadRevision;
    const container = $("#bookings-list");
    container.replaceChildren(make("div", "Loading your bookings…", "empty-panel"));
    showNotice("");

    const params = new URLSearchParams({
        page: String(state.page),
        size: String(state.size),
        sort: state.sort
    });
    if (state.q) params.set("q", state.q);
    if (state.status) params.set("status", state.status);
    if (state.startDateFrom) params.set("startDateFrom", state.startDateFrom);
    if (state.endDateTo) params.set("endDateTo", state.endDateTo);

    try {
        const [pageData] = await Promise.all([
            api(BOOKINGS_API + "?" + params.toString()),
            loadSummaryCounts()
        ]);
        if (rev !== loadRevision) return;

        const todayIst = istTodayString();
        if (!pageData.items.length) {
            const empty = make("div", null, "empty-panel");
            empty.append(
                make("h3", "No bookings match this view"),
                make("p", "Browse available lab robotics hardware and submit your first booking request."),
                link("Browse Equipment", "/marketplace.html", "primary")
            );
            container.replaceChildren(empty);
        } else {
            container.replaceChildren(...pageData.items.map(b => buildBookingCard(b, todayIst)));
        }

        const totalPages = Math.max(1, pageData.totalPages || 1);
        $("#bookings-pages").hidden = totalPages <= 1;
        $("#bk-page-label").textContent = `Page ${pageData.page + 1} of ${totalPages}`;
        $("#bk-prev").disabled = pageData.page <= 0;
        $("#bk-next").disabled = pageData.page + 1 >= totalPages;
    } catch (error) {
        if (rev !== loadRevision) return;
        if (error.status === 401) {
            location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
            return;
        }
        showNotice(error.message, true);
        container.replaceChildren(make("div", error.message, "empty-panel"));
    }
}

async function init() {
    highlightCurrentNav();
    const profile = await requireStudentSession();
    if (!profile) return;
    wireSignOut("#logout");

    if (profile.role !== "STUDENT") {
        const guard = $("#bookings-role-guard");
        guard.hidden = false;
        guard.replaceChildren(
            make("h2", "Student workspace only"),
            make("p", "My Bookings is dedicated to student rental requests. Return to your role workspace."),
            link("Go to Workspace", "/dashboard.html", "primary")
        );
        return;
    }

    $("#bookings-view").hidden = false;
    await initStudentNotificationBell();

    $("#booking-filters").addEventListener("submit", e => {
        e.preventDefault();
        state.q = $("#f-q").value.trim();
        state.status = $("#f-status").value;
        state.startDateFrom = $("#f-start").value;
        state.endDateTo = $("#f-end").value;
        state.sort = $("#f-sort").value || "newest";
        if (state.startDateFrom && state.endDateTo && state.startDateFrom > state.endDateTo) {
            showNotice("From date cannot be after To date.", true);
            return;
        }
        state.page = 0;
        loadBookings();
    });

    $("#f-clear").addEventListener("click", () => {
        $("#booking-filters").reset();
        Object.assign(state, {page: 0, q: "", status: "", startDateFrom: "", endDateTo: "", sort: "newest"});
        loadBookings();
    });

    $("#refresh-bookings").addEventListener("click", () => loadBookings());
    $("#bk-prev").addEventListener("click", () => {
        if (state.page > 0) {
            state.page--;
            loadBookings();
        }
    });
    $("#bk-next").addEventListener("click", () => {
        state.page++;
        loadBookings();
    });

    // Event delegation for View Details and Cancel Booking buttons
    $("#bookings-list").addEventListener("click", async e => {
        const btn = e.target.closest("button[data-action]");
        if (!btn) return;
        const card = btn.closest("[data-booking-id]");
        if (!card) return;
        const bookingId = card.dataset.bookingId;
        const version = Number(card.dataset.bookingVersion);
        const actionType = btn.dataset.action;

        if (actionType === "detail") {
            btn.disabled = true;
            try {
                const detail = await api(`${BOOKINGS_API}/${encodeURIComponent(bookingId)}`);
                openBookingDetailModal(detail);
            } catch (error) {
                showToast(error.message, "error");
            } finally {
                btn.disabled = false;
            }
            return;
        }

        if (actionType === "cancel") {
            const answer = await confirmDialog({
                title: "Cancel booking request?",
                message: "Cancelling releases any confirmed reservation slot immediately and cannot be undone.",
                confirmLabel: "Confirm cancellation",
                allowReason: true,
                reasonLabel: "Cancellation reason (optional)",
                reasonPlaceholder: "Optional reason for owner reference…"
            });
            if (!answer.confirmed) return;

            btn.disabled = true;
            btn.textContent = "Cancelling…";
            try {
                await api(`${BOOKINGS_API}/${encodeURIComponent(bookingId)}/cancel`, "POST", {
                    reason: answer.reason || null,
                    version: Number.isFinite(version) ? version : null
                });
                showToast("Booking cancelled.");
                await loadBookings();
            } catch (error) {
                showToast(error.message, "error");
                showNotice(error.message, true);
                btn.disabled = false;
                btn.textContent = "Cancel booking";
            }
        }
    });

    await loadBookings();
}

init();
