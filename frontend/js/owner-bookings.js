import {api} from "./api.js";
import {
    BOOKINGS_API,
    addDays,
    debounce,
    formatDateTime,
    formatInr,
    istTodayString,
    link,
    make,
    renderEquipmentImage,
    statusPill
} from "./booking-shared.js";
import {
    $,
    bindModalControls,
    clearConflictBanner,
    el,
    initVerifiedOwnerWorkspace,
    openModal,
    setBannerNotice,
    setSidebarActive,
    showConflictBanner,
    toast,
    wireModalReturnFocus
} from "./owner-shell.js";

const OWNER_BOOKINGS_API = "/api/v1/owner/bookings";
const OWNER_WAITLIST_API = "/api/v1/owner/waitlist";
const OWNER_EQUIPMENT_API = "/api/v1/owner/equipment";
const WEEKDAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
const MONTH_NAMES = [
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December"
];

const CAUSE_LABELS = {
    OVERLAPPING_CONFIRMED: "Overlapping confirmed reservation",
    DAMAGED_EQUIPMENT: "Damaged units in stock",
    UNDER_MAINTENANCE: "Units under bench maintenance",
    RETIRED_UNITS: "Retired units",
    STOCK_REDUCTION: "Stock reduced below bookings",
    INSUFFICIENT_CAPACITY: "Insufficient healthy capacity",
    OVERDUE_ISSUED: "Overdue issued custody",
    UNTRACKED_ISSUED: "Issued ledger units",
    INACTIVE_LISTING: "Listing is INACTIVE"
};

const todayIst = istTodayString();
const [initYear, initMonth] = todayIst.split("-").map(Number);

const state = {
    page: 0,
    size: 8,
    status: "",
    equipmentId: "",
    startDateFrom: "",
    endDateTo: "",
    sort: "newest",
    q: "",
    calYear: initYear,
    calMonth: initMonth,
    calEquipmentId: "",
    selectedDate: todayIst,
    calendarData: null,
    equipmentList: [],
    lastBookingsPage: null,
    sequences: {summary: 0, list: 0, calendar: 0, conflicts: 0, approveAvail: 0},
    controllers: {summary: null, list: null, calendar: null, conflicts: null, approveAvail: null},
    activeBooking: null
};

function isoMonthStart(year, month) {
    return `${String(year).padStart(4, "0")}-${String(month).padStart(2, "0")}-01`;
}

function nextMonthYearMonth(year, month) {
    return month === 12 ? {year: year + 1, month: 1} : {year, month: month + 1};
}

function prevMonthYearMonth(year, month) {
    return month === 1 ? {year: year - 1, month: 12} : {year, month: month - 1};
}

function daysInMonth(year, month) {
    return new Date(Date.UTC(year, month, 0)).getUTCDate();
}

function mondayFirstOffset(isoDate) {
    const [y, m, d] = isoDate.split("-").map(Number);
    const utcDay = new Date(Date.UTC(y, m - 1, d)).getUTCDay(); // 0=Sun..6=Sat
    return (utcDay + 6) % 7; // 0=Mon..6=Sun
}

function nextSignal(channel) {
    if (state.controllers[channel]) {
        state.controllers[channel].abort();
    }
    const ctrl = new AbortController();
    state.controllers[channel] = ctrl;
    state.sequences[channel] += 1;
    return {signal: ctrl.signal, seq: state.sequences[channel]};
}

function populateEquipmentDropdowns(items) {
    for (const selector of ["#ob-equipment", "#cal-equipment"]) {
        const select = $(selector);
        if (!select) continue;
        const prev = select.value;
        select.replaceChildren(el("option", "All owner equipment", ""));
        select.firstElementChild.value = "";
        for (const item of items) {
            const opt = el("option", `${item.name} (${item.status})`, "");
            opt.value = String(item.id);
            select.append(opt);
        }
        if (prev && items.some(i => String(i.id) === prev)) {
            select.value = prev;
        }
    }
}

async function loadOwnerEquipment() {
    try {
        const items = await api(OWNER_EQUIPMENT_API);
        state.equipmentList = Array.isArray(items) ? items : [];
        populateEquipmentDropdowns(state.equipmentList);
    } catch {
        state.equipmentList = [];
    }
}

async function loadKpisAndConflicts() {
    const {signal, seq} = nextSignal("summary");
    const {signal: confSignal, seq: confSeq} = nextSignal("conflicts");
    const container = $("#conflicts-container");
    const badge = $("#conflicts-badge");
    badge.textContent = "Checking…";

    try {
        const [summary, wlSummary, conflictReport] = await Promise.all([
            api(`${OWNER_BOOKINGS_API}/summary`, "GET", undefined, {signal}),
            api(`${OWNER_WAITLIST_API}/summary`, "GET", undefined, {signal}),
            api(`${OWNER_BOOKINGS_API}/conflict-report`, "GET", undefined, {signal: confSignal})
        ]);
        if (seq !== state.sequences.summary || confSeq !== state.sequences.conflicts) return;

        $("#kpi-total").textContent = String(summary.totalBookings ?? 0);
        $("#kpi-pending").textContent = String(summary.pendingCount ?? 0);
        $("#kpi-pending-value").textContent = `Est. ${formatInr(summary.pendingEstimatedTotal || 0)}`;
        $("#kpi-confirmed").textContent = String(summary.confirmedCount ?? 0);
        $("#kpi-confirmed-value").textContent = `Committed ${formatInr(summary.activeCommittedTotal || 0)}`;
        $("#kpi-cancelled").textContent = String(summary.cancelledCount ?? 0);
        $("#kpi-rejected").textContent = String(summary.rejectedCount ?? 0);
        $("#kpi-expired").textContent = String(summary.expiredCount ?? 0);
        const wlDemand = (wlSummary.waitingCount || 0) + (wlSummary.notifiedCount || 0);
        $("#kpi-waitlist").textContent = String(wlDemand);

        const totalConflicts = (conflictReport.confirmedShortfallCount || 0) + (conflictReport.pendingBlockedCount || 0);
        $("#kpi-conflicts").textContent = String(totalConflicts);
        $("#kpi-conflicts-sub").textContent =
            `${conflictReport.confirmedShortfallCount || 0} confirmed · ${conflictReport.pendingBlockedCount || 0} pending`;

        renderConflicts(conflictReport);
    } catch (error) {
        if (error.name === "AbortError") return;
        badge.textContent = "Load failed";
        container.replaceChildren(el("p", error.message, "dialog-error"));
    }
}

function renderConflicts(report) {
    const container = $("#conflicts-container");
    const badge = $("#conflicts-badge");
    const alerts = Array.isArray(report?.alerts) ? report.alerts : [];
    const confirmedShortfalls = alerts.filter(a => a.severity === "CONFIRMED_SHORTFALL");
    const pendingBlocks = alerts.filter(a => a.severity === "PENDING_CAPACITY_BLOCK");

    if (!alerts.length) {
        badge.className = "badge badge-available";
        badge.textContent = "0 conflicts";
        const ok = make("div", null, "empty-panel");
        ok.append(
            make("strong", "All reservations fit healthy capacity"),
            make("p", "No confirmed booking shortfalls, damaged-stock overbookings, or blocked pending requests detected.", "metadata")
        );
        container.replaceChildren(ok);
        return;
    }

    badge.className = confirmedShortfalls.length > 0 ? "badge badge-damaged" : "badge badge-maintenance";
    badge.textContent = `${confirmedShortfalls.length} confirmed shortfall · ${pendingBlocks.length} pending blocked`;

    const nodes = [];
    if (confirmedShortfalls.length) {
        nodes.push(make("h3", `Confirmed Reservation Shortfalls (${confirmedShortfalls.length})`));
        for (const a of confirmedShortfalls) {
            nodes.push(buildConflictCard(a, false));
        }
    }
    if (pendingBlocks.length) {
        nodes.push(make("h3", `Pending Requests Blocked by Capacity / Overlaps (${pendingBlocks.length})`));
        for (const a of pendingBlocks) {
            nodes.push(buildConflictCard(a, true));
        }
    }
    container.replaceChildren(...nodes);
}

function buildConflictCard(alert, isPendingBlock) {
    const card = make("article", null, "conflict-card" + (isPendingBlock ? " pending-block" : ""));
    const head = make("div", null, "conflict-head");
    const left = make("div", null, "booking-top");
    left.append(
        make("span", isPendingBlock ? "PENDING CAPACITY CONFLICT" : "CONFIRMED SHORTFALL",
            "badge " + (isPendingBlock ? "badge-maintenance" : "badge-damaged")),
        make("span", alert.bookingReference, "booking-ref"),
        statusPill(alert.bookingStatus)
    );
    const right = make("span", `${alert.startDate} → ${alert.endDate}`, "metadata");
    head.append(left, right);

    const title = make("strong", `${alert.equipmentName} — Student: ${alert.studentName}` +
        (alert.studentInstitution ? ` (${alert.studentInstitution})` : ""));
    const statsLine = make(
        "p",
        `Requested: ${alert.requestedQuantity} · Healthy working capacity: ${alert.workingCapacity} / ${alert.totalListedQuantity} ` +
        `(Damaged: ${alert.damagedQuantity}, Maintenance: ${alert.maintenanceQuantity}, Retired: ${alert.retiredQuantity}) · ` +
        `Peak committed: ${alert.peakCommittedQuantity} · Available: ${alert.availableQuantity} · Shortfall: ${alert.shortfallQuantity}`,
        "metadata"
    );

    const chips = make("div", null, "cause-chips");
    for (const code of alert.causes || []) {
        chips.append(make("span", CAUSE_LABELS[code] || code, "cause-chip"));
    }

    const actions = make("div", null, "booking-actions");
    const reviewBtn = make("button", isPendingBlock ? "Review & Reject" : "Inspect / Cancel", "secondary btn-sm");
    reviewBtn.type = "button";
    reviewBtn.addEventListener("click", async () => {
        try {
            const fullBooking = await api(`${BOOKINGS_API}/${encodeURIComponent(alert.bookingId)}`);
            if (isPendingBlock) {
                openRejectModal(fullBooking, reviewBtn);
            } else {
                openCancelModal(fullBooking, reviewBtn);
            }
        } catch (err) {
            toast(err.message, true);
        }
    });
    actions.append(reviewBtn, link("Inventory", "/inventory.html#stock", "secondary btn-sm"), link("Maintenance", "/maintenance.html", "secondary btn-sm"));

    card.append(head, title, make("p", alert.summary, "metadata"), statsLine, chips, actions);
    return card;
}

function renderBookingCard(b) {
    const card = make("article", null, "booking-item-card");
    card.dataset.bookingId = String(b.id);

    const thumb = make("div", null, "booking-thumb");
    renderEquipmentImage(thumb, b.equipmentId, b.equipmentName, b.imageKey);

    const meta = make("div", null, "booking-meta");
    const top = make("div", null, "booking-top");
    top.append(make("span", b.bookingReference, "booking-ref"), statusPill(b.status));
    if (b.capacityConflict) {
        top.append(make("span", `Capacity shortfall: ${b.capacityShortfall} unit(s)`, "badge badge-damaged"));
    }

    const title = make("h3");
    title.append(link(b.equipmentName, `/equipment.html?id=${encodeURIComponent(b.equipmentId)}`));

    const studentLine = make(
        "p",
        `Student: ${b.studentName}` + (b.studentInstitution ? ` · ${b.studentInstitution}` : "") +
        ` · Pickup location: ${b.equipmentLocation}`,
        "metadata"
    );
    const windowLine = make(
        "p",
        `Dates: ${b.startDate} → ${b.endDate} · ${b.rentalDays} ${b.rentalDays === 1 ? "day" : "days"} (pickup inclusive, return exclusive) · Qty: ${b.requestedQuantity}`,
        "metadata"
    );
    const moneyLine = make(
        "p",
        `Rate ${formatInr(b.dailyRateSnapshot)}/day · Subtotal ${formatInr(b.rentalSubtotal)} · Deposit ${formatInr(b.refundableDepositSnapshot)} · Total ${formatInr(b.totalEstimatedAmount)}`,
        "metadata"
    );
    const tsLine = make("p", `Requested: ${formatDateTime(b.requestedAt)}`, "metadata");

    meta.append(top, title, studentLine, windowLine, moneyLine, tsLine);
    if (b.purposeNotes) {
        meta.append(make("p", `Project purpose: ${b.purposeNotes}`, "reason-note"));
    }
    if (b.cancellationReason) {
        meta.append(make("p", `Decision reason: ${b.cancellationReason}`, "reason-note"));
    }

    const actions = make("div", null, "booking-card-actions");
    if (b.status === "PENDING") {
        const approveBtn = make("button", "Review & Approve", "primary btn-sm");
        approveBtn.type = "button";
        approveBtn.dataset.action = "approve";
        const rejectBtn = make("button", "Reject", "btn-danger btn-sm");
        rejectBtn.type = "button";
        rejectBtn.dataset.action = "reject";
        const cancelBtn = make("button", "Cancel booking", "secondary btn-sm");
        cancelBtn.type = "button";
        cancelBtn.dataset.action = "cancel";
        actions.append(approveBtn, rejectBtn, cancelBtn);
    } else if (b.status === "CONFIRMED") {
        const cancelBtn = make("button", "Cancel booking", "btn-danger btn-sm");
        cancelBtn.type = "button";
        cancelBtn.dataset.action = "cancel";
        actions.append(cancelBtn, link("Handover QR", "/owner-handover.html", "secondary btn-sm"));
    } else if (b.status === "ISSUED") {
        actions.append(link("Return QR", "/owner-handover.html", "secondary btn-sm"));
    }
    const detailBtn = make("button", "Details", "secondary btn-sm");
    detailBtn.type = "button";
    detailBtn.dataset.action = "detail";
    actions.append(detailBtn);

    card.append(thumb, meta, actions);
    return card;
}

async function loadBookings() {
    const errEl = $("#ob-filter-error");
    errEl.hidden = true;
    if (state.startDateFrom && state.endDateTo && state.startDateFrom > state.endDateTo) {
        errEl.textContent = "Pickup from date cannot be after Return to date.";
        errEl.hidden = false;
        return;
    }

    const listEl = $("#ob-list");
    listEl.replaceChildren(
        make("div", null, "skeleton"),
        make("div", null, "skeleton")
    );

    const {signal, seq} = nextSignal("list");
    const params = new URLSearchParams({
        page: String(state.page),
        size: String(state.size),
        sort: state.sort
    });
    if (state.status) params.set("status", state.status);
    if (state.equipmentId) params.set("equipmentId", state.equipmentId);
    if (state.startDateFrom) params.set("startDateFrom", state.startDateFrom);
    if (state.endDateTo) params.set("endDateTo", state.endDateTo);
    if (state.q.trim()) params.set("q", state.q.trim());

    try {
        const data = await api(`${OWNER_BOOKINGS_API}?${params.toString()}`, "GET", undefined, {signal});
        if (seq !== state.sequences.list) return;
        state.lastBookingsPage = data;

        const items = Array.isArray(data.items) ? data.items : [];
        if (!items.length) {
            const empty = make("div", null, "empty-panel");
            empty.append(
                make("h3", "No matching booking requests"),
                make("p", "Adjust your status, equipment, date range, or search filters to view requests.")
            );
            listEl.replaceChildren(empty);
        } else {
            listEl.replaceChildren(...items.map(renderBookingCard));
        }

        const totalPages = Math.max(1, data.totalPages || 1);
        $("#ob-page-info").textContent = `Page ${data.page + 1} of ${totalPages} · ${data.totalElements} bookings`;
        $("#ob-prev").disabled = data.page <= 0;
        $("#ob-next").disabled = data.page + 1 >= totalPages;
    } catch (error) {
        if (error.name === "AbortError") return;
        const errBox = make("div", null, "empty-panel");
        errBox.append(
            make("strong", "Could not load booking requests"),
            make("p", error.message, "dialog-error")
        );
        listEl.replaceChildren(errBox);
    }
}

async function loadCalendar() {
    const grid = $("#cal-grid");
    const fromDate = isoMonthStart(state.calYear, state.calMonth);
    const nextYm = nextMonthYearMonth(state.calYear, state.calMonth);
    const toDate = isoMonthStart(nextYm.year, nextYm.month);
    $("#cal-month-label").textContent = `${MONTH_NAMES[state.calMonth - 1]} ${state.calYear}`;

    const {signal, seq} = nextSignal("calendar");
    const params = new URLSearchParams({from: fromDate, to: toDate});
    if (state.calEquipmentId) params.set("equipmentId", state.calEquipmentId);

    try {
        const cal = await api(`${OWNER_BOOKINGS_API}/calendar?${params.toString()}`, "GET", undefined, {signal});
        if (seq !== state.sequences.calendar) return;
        state.calendarData = cal;
        if (cal.timezone) {
            $("#cal-timezone").textContent = `${cal.timezone} · Start inclusive, Return exclusive`;
        }
        renderCalendarGrid(cal);
        renderSelectedDayDetail(cal);
    } catch (error) {
        if (error.name === "AbortError") return;
        grid.replaceChildren(make("p", error.message, "dialog-error"));
    }
}

function bookingsCoveringDay(bookings, dayIso) {
    return bookings.filter(b => b.startDate <= dayIso && dayIso < b.endDate);
}

function renderCalendarGrid(cal) {
    const grid = $("#cal-grid");
    const nodes = WEEKDAYS.map(w => make("div", w, "calendar-weekday"));

    const firstDay = isoMonthStart(state.calYear, state.calMonth);
    const offset = mondayFirstOffset(firstDay);
    const totalDays = daysInMonth(state.calYear, state.calMonth);
    const bookings = cal.bookings || [];
    const totalWorking = (cal.equipmentCapacities || []).reduce((acc, eq) => acc + (eq.workingCapacity || 0), 0);

    // Ensure selectedDate stays inside viewed month when switching months
    if (!state.selectedDate.startsWith(firstDay.slice(0, 7))) {
        state.selectedDate = todayIst.startsWith(firstDay.slice(0, 7)) ? todayIst : firstDay;
    }

    for (let i = 0; i < offset; i++) {
        const blank = make("div", null, "calendar-day outside");
        blank.setAttribute("aria-hidden", "true");
        nodes.push(blank);
    }

    for (let d = 1; d <= totalDays; d++) {
        const dayIso = `${firstDay.slice(0, 8)}${String(d).padStart(2, "0")}`;
        const covering = bookingsCoveringDay(bookings, dayIso);
        const committed = covering.filter(b => b.status === "CONFIRMED" || b.status === "ISSUED");
        const pending = covering.filter(b => b.status === "PENDING");
        const committedUnits = committed.reduce((sum, b) => sum + b.requestedQuantity, 0);
        const hasShortfall = committed.some(b => b.capacityConflict) || (totalWorking > 0 && committedUnits > totalWorking);

        const cell = make("button", null, "calendar-day");
        cell.type = "button";
        cell.dataset.date = dayIso;
        if (dayIso === todayIst) cell.classList.add("today");
        if (dayIso === state.selectedDate) {
            cell.classList.add("selected");
            cell.setAttribute("aria-pressed", "true");
        } else {
            cell.setAttribute("aria-pressed", "false");
        }
        if (hasShortfall) cell.classList.add("has-conflict");
        cell.setAttribute(
            "aria-label",
            `${dayIso}: ${committed.length} confirmed reservations (${committedUnits} units), ${pending.length} pending requests`
        );

        const header = make("span", null, "cal-day-num");
        header.append(make("span", String(d)));
        if (hasShortfall) {
            header.append(make("span", "!", "badge badge-damaged"));
        }
        cell.append(header);

        if (committed.length > 0) {
            cell.append(make("span", `${committedUnits} unit${committedUnits === 1 ? "" : "s"} locked`, "cal-pill confirmed"));
        }
        if (pending.length > 0) {
            cell.append(make("span", `${pending.length} pending req`, "cal-pill pending"));
        }
        if (hasShortfall) {
            cell.append(make("span", "Capacity conflict", "cal-pill conflict"));
        }

        nodes.push(cell);
    }

    grid.replaceChildren(...nodes);
}

function renderSelectedDayDetail(cal) {
    const detailEl = $("#cal-day-detail");
    const day = state.selectedDate;
    const bookings = cal.bookings || [];
    const covering = bookingsCoveringDay(bookings, day);
    const committed = covering.filter(b => b.status === "CONFIRMED" || b.status === "ISSUED");
    const pending = covering.filter(b => b.status === "PENDING");

    const heading = make("div", null, "section-head");
    heading.append(
        make("h3", `Schedule for ${day} (${cal.timezone || "Asia/Kolkata"})`),
        make("span", `${committed.length} locked · ${pending.length} pending (unlocked)`, "metadata")
    );

    const nodes = [heading];

    const caps = cal.equipmentCapacities || [];
    if (caps.length) {
        const capSummary = make("div", null, "cause-chips");
        for (const eq of caps) {
            const used = committed
                .filter(b => b.equipmentId === eq.equipmentId)
                .reduce((s, b) => s + b.requestedQuantity, 0);
            const openUnits = Math.max(0, eq.workingCapacity - used);
            const chipText = `${eq.equipmentName}: ${used}/${eq.workingCapacity} committed (${openUnits} open` +
                (eq.damagedQuantity || eq.maintenanceQuantity
                    ? `, ${eq.damagedQuantity} dmg, ${eq.maintenanceQuantity} maint`
                    : "") + ")";
            const chip = make("span", chipText, "cause-chip");
            if (used > eq.workingCapacity) {
                chip.style.borderColor = "#e11d48";
                chip.style.color = "#9f1239";
            }
            capSummary.append(chip);
        }
        nodes.push(capSummary);
    }

    if (!covering.length) {
        nodes.push(make("p", "No confirmed reservations or pending requests on this IST date.", "metadata"));
        detailEl.replaceChildren(...nodes);
        return;
    }

    for (const b of committed) {
        const row = make("div", null, "timeline-item");
        const top = make("div", null, "timeline-top");
        top.append(make("span", b.bookingReference, "booking-ref"), statusPill(b.status));
        if (b.capacityConflict) {
            top.append(make("span", `Shortfall: ${b.capacityShortfall} unit(s)`, "badge badge-damaged"));
        }
        row.append(
            top,
            make("strong", `${b.equipmentName} — Qty ${b.requestedQuantity} (${b.startDate} → ${b.endDate})`),
            make("p", `Student: ${b.studentName}` + (b.studentInstitution ? ` (${b.studentInstitution})` : ""), "metadata")
        );
        const actions = make("div", null, "booking-actions");
        const inspectBtn = make("button", "Details", "secondary btn-sm");
        inspectBtn.type = "button";
        inspectBtn.addEventListener("click", () => openDetailModal(b, inspectBtn));
        actions.append(inspectBtn);
        if (b.status === "CONFIRMED") {
            const cancelBtn = make("button", "Cancel booking", "btn-danger btn-sm");
            cancelBtn.type = "button";
            cancelBtn.addEventListener("click", () => openCancelModal(b, cancelBtn));
            actions.append(cancelBtn);
        }
        row.append(actions);
        nodes.push(row);
    }

    for (const b of pending) {
        const row = make("div", null, "timeline-item");
        row.style.borderLeftColor = "#d97706";
        const top = make("div", null, "timeline-top");
        top.append(
            make("span", b.bookingReference, "booking-ref"),
            statusPill(b.status),
            make("span", "Does NOT reserve capacity", "badge badge-amber")
        );
        row.append(
            top,
            make("strong", `${b.equipmentName} — Qty ${b.requestedQuantity} (${b.startDate} → ${b.endDate})`),
            make("p", `Requested by ${b.studentName}` + (b.studentInstitution ? ` (${b.studentInstitution})` : ""), "metadata")
        );
        const actions = make("div", null, "booking-actions");
        const approveBtn = make("button", "Review & Approve", "primary btn-sm");
        approveBtn.type = "button";
        approveBtn.addEventListener("click", () => openApproveModal(b, approveBtn));
        const rejectBtn = make("button", "Reject", "btn-danger btn-sm");
        rejectBtn.type = "button";
        rejectBtn.addEventListener("click", () => openRejectModal(b, rejectBtn));
        actions.append(approveBtn, rejectBtn);
        row.append(actions);
        nodes.push(row);
    }

    detailEl.replaceChildren(...nodes);
}

async function openApproveModal(booking, opener) {
    state.activeBooking = booking;
    const dialog = $("#approve-dialog");
    const availBox = $("#approve-avail-box");
    const statsEl = $("#approve-stats");
    const errEl = $("#approve-error");
    const noteEl = $("#approve-note");
    const confirmBtn = $("#approve-confirm-btn");

    $("#approve-summary").textContent =
        `${booking.bookingReference} · ${booking.equipmentName} · Student: ${booking.studentName} · ` +
        `${booking.startDate} → ${booking.endDate} (${booking.rentalDays} days) · Qty ${booking.requestedQuantity} · ` +
        `Total ${formatInr(booking.totalEstimatedAmount)}`;
    noteEl.value = "";
    errEl.hidden = true;
    errEl.textContent = "";
    availBox.className = "avail-box loading";
    availBox.textContent = "Checking live date-specific equipment capacity…";
    statsEl.replaceChildren();
    confirmBtn.disabled = true;
    confirmBtn.textContent = "Confirm & Approve";

    openModal(dialog, opener);

    const {signal, seq} = nextSignal("approveAvail");
    const qs = new URLSearchParams({
        startDate: booking.startDate,
        endDate: booking.endDate,
        quantity: String(booking.requestedQuantity)
    }).toString();

    try {
        const avail = await api(
            `/api/v1/equipment/${encodeURIComponent(booking.equipmentId)}/availability?${qs}`,
            "GET",
            undefined,
            {signal}
        );
        if (seq !== state.sequences.approveAvail) return;

        const facts = [
            ["Working capacity", `${avail.workingCapacity} healthy units`],
            ["Available for window", `${avail.availableQuantity} unit(s)`],
            ["Overlapping locked", `${avail.overlappingConfirmedCount} confirmed, ${avail.overlappingIssuedCount} issued`],
            ["Damaged / Maintenance", `${avail.damagedQuantity} damaged, ${avail.maintenanceQuantity} under maintenance`]
        ];
        statsEl.replaceChildren(...facts.map(([k, v]) => {
            const box = make("div", null, "meta-item");
            box.append(make("dt", k), make("dd", v));
            return box;
        }));

        if (avail.fulfillable) {
            availBox.className = "avail-box ok";
            availBox.replaceChildren(
                make("strong", `Capacity verified · ${avail.availableQuantity} open for ${booking.requestedQuantity} requested`),
                make("span", "Confirming runs an atomic pessimistic lock on the server before marking CONFIRMED.")
            );
            confirmBtn.disabled = false;
        } else {
            availBox.className = "avail-box warn";
            availBox.replaceChildren(
                make("strong", `Availability conflict · Only ${avail.availableQuantity} unit(s) open`),
                make("span", "Another confirmed reservation, damage report, or maintenance hold leaves insufficient stock for this request.")
            );
            confirmBtn.disabled = true;
        }
    } catch (error) {
        if (error.name === "AbortError") return;
        availBox.className = "avail-box error";
        availBox.textContent = error.message;
        confirmBtn.disabled = true;
    }
}

function openRejectModal(booking, opener) {
    state.activeBooking = booking;
    $("#reject-summary").textContent =
        `${booking.bookingReference} · ${booking.equipmentName} · ${booking.startDate} → ${booking.endDate} · Qty ${booking.requestedQuantity}`;
    $("#reject-reason").value = "";
    $("#reject-error").hidden = true;
    $("#reject-confirm-btn").disabled = false;
    $("#reject-confirm-btn").textContent = "Reject Booking";
    openModal($("#reject-dialog"), opener);
}

function openCancelModal(booking, opener) {
    state.activeBooking = booking;
    $("#cancel-summary").textContent =
        `${booking.bookingReference} (${booking.status}) · ${booking.equipmentName} · ${booking.startDate} → ${booking.endDate}`;
    $("#cancel-impact-note").textContent = booking.status === "CONFIRMED"
        ? "Cancelling a CONFIRMED reservation releases locked physical dates and notifies eligible FIFO waitlist students."
        : "Cancelling this PENDING request closes it permanently and records your audit reason.";
    $("#cancel-reason").value = "";
    $("#cancel-error").hidden = true;
    $("#cancel-confirm-btn").disabled = false;
    $("#cancel-confirm-btn").textContent = "Confirm Cancellation";
    openModal($("#cancel-dialog"), opener);
}

function openDetailModal(b, opener) {
    const body = $("#detail-body");
    const grid = make("dl", null, "meta-grid");
    const rows = [
        ["Reference", b.bookingReference],
        ["Status", b.status],
        ["Equipment", b.equipmentName],
        ["Student", b.studentName + (b.studentInstitution ? ` (${b.studentInstitution})` : "")],
        ["Pickup / Return (IST)", `${b.startDate} → ${b.endDate} (${b.rentalDays} days)`],
        ["Requested quantity", String(b.requestedQuantity)],
        ["Daily rate snapshot", formatInr(b.dailyRateSnapshot)],
        ["Rental subtotal", formatInr(b.rentalSubtotal)],
        ["Refundable deposit", formatInr(b.refundableDepositSnapshot)],
        ["Total estimated", formatInr(b.totalEstimatedAmount)],
        ["Requested at", formatDateTime(b.requestedAt)],
        ["Approved at", formatDateTime(b.approvedAt)],
        ["Pending deadline", formatDateTime(b.expiresAt)]
    ];
    for (const [k, v] of rows) {
        const cell = make("div", null, "meta-item");
        cell.append(make("dt", k), make("dd", v));
        grid.append(cell);
    }
    const nodes = [grid];
    if (b.capacityConflict) {
        nodes.push(make("p", `Capacity conflict: Shortfall of ${b.capacityShortfall} unit(s) against current healthy inventory.`, "dialog-error"));
    }
    if (b.purposeNotes) {
        nodes.push(make("p", `Project purpose: ${b.purposeNotes}`, "reason-note"));
    }
    if (b.cancellationReason) {
        nodes.push(make("p", `Reason: ${b.cancellationReason}`, "reason-note"));
    }
    body.replaceChildren(...nodes);
    openModal($("#detail-dialog"), opener);
}

async function refreshAll({clearNotice = true} = {}) {
    clearConflictBanner();
    if (clearNotice) setBannerNotice("");
    await Promise.all([loadKpisAndConflicts(), loadBookings(), loadCalendar()]);
}

function bindEvents() {
    for (const id of ["#approve-dialog", "#reject-dialog", "#cancel-dialog", "#detail-dialog"]) {
        const dlg = $(id);
        bindModalControls(dlg);
        wireModalReturnFocus(dlg);
    }

    $("#refresh-all-btn").addEventListener("click", () => refreshAll());
    $("#ob-refresh").addEventListener("click", () => refreshAll());

    const debouncedSearch = debounce(() => {
        state.q = $("#ob-search").value;
        state.page = 0;
        loadBookings();
    }, 250);
    $("#ob-search").addEventListener("input", debouncedSearch);

    for (const [sel, key] of [
        ["#ob-status", "status"],
        ["#ob-equipment", "equipmentId"],
        ["#ob-from", "startDateFrom"],
        ["#ob-to", "endDateTo"],
        ["#ob-sort", "sort"]
    ]) {
        $(sel).addEventListener("change", e => {
            state[key] = e.target.value;
            state.page = 0;
            loadBookings();
        });
    }

    $("#ob-reset").addEventListener("click", () => {
        state.q = "";
        state.status = "";
        state.equipmentId = "";
        state.startDateFrom = "";
        state.endDateTo = "";
        state.sort = "newest";
        state.page = 0;
        $("#ob-search").value = "";
        $("#ob-status").value = "";
        $("#ob-equipment").value = "";
        $("#ob-from").value = "";
        $("#ob-to").value = "";
        $("#ob-sort").value = "newest";
        loadBookings();
    });

    $("#ob-prev").addEventListener("click", () => {
        if (state.page > 0) {
            state.page -= 1;
            loadBookings();
        }
    });
    $("#ob-next").addEventListener("click", () => {
        state.page += 1;
        loadBookings();
    });

    $("#ob-list").addEventListener("click", e => {
        const btn = e.target.closest("button[data-action]");
        if (!btn) return;
        const card = btn.closest("[data-booking-id]");
        if (!card) return;
        const id = Number(card.dataset.bookingId);
        const booking = (state.lastBookingsPage?.items || []).find(b => b.id === id);
        if (!booking) return;

        const action = btn.dataset.action;
        if (action === "approve") openApproveModal(booking, btn);
        else if (action === "reject") openRejectModal(booking, btn);
        else if (action === "cancel") openCancelModal(booking, btn);
        else if (action === "detail") openDetailModal(booking, btn);
    });

    $("#cal-prev").addEventListener("click", () => {
        const prev = prevMonthYearMonth(state.calYear, state.calMonth);
        state.calYear = prev.year;
        state.calMonth = prev.month;
        loadCalendar();
    });
    $("#cal-next").addEventListener("click", () => {
        const next = nextMonthYearMonth(state.calYear, state.calMonth);
        state.calYear = next.year;
        state.calMonth = next.month;
        loadCalendar();
    });
    $("#cal-today").addEventListener("click", () => {
        state.calYear = initYear;
        state.calMonth = initMonth;
        state.selectedDate = todayIst;
        loadCalendar();
    });
    $("#cal-equipment").addEventListener("change", e => {
        state.calEquipmentId = e.target.value;
        loadCalendar();
    });
    $("#cal-grid").addEventListener("click", e => {
        const btn = e.target.closest("button[data-date]");
        if (!btn) return;
        state.selectedDate = btn.dataset.date;
        if (state.calendarData) {
            renderCalendarGrid(state.calendarData);
            renderSelectedDayDetail(state.calendarData);
        }
    });

    $("#approve-confirm-btn").addEventListener("click", async () => {
        const b = state.activeBooking;
        if (!b) return;
        const btn = $("#approve-confirm-btn");
        const errEl = $("#approve-error");
        errEl.hidden = true;
        btn.disabled = true;
        btn.textContent = "Approving…";
        try {
            const approved = await api(`${OWNER_BOOKINGS_API}/${encodeURIComponent(b.id)}/approve`, "POST", {
                version: b.version,
                ownerNotes: $("#approve-note").value.trim() || null
            });
            $("#approve-dialog").close();
            setBannerNotice(`Confirmed ${approved.bookingReference} (${approved.startDate} → ${approved.endDate}).`);
            toast(`Booking ${approved.bookingReference} confirmed.`);
            await refreshAll({clearNotice: false});
        } catch (error) {
            btn.disabled = false;
            btn.textContent = "Confirm & Approve";
            if (error.status === 409) {
                $("#approve-dialog").close();
                showConflictBanner(error.message, refreshAll);
                $("#conflict-banner").scrollIntoView({behavior: "smooth", block: "nearest"});
                toast(error.message, true);
            } else {
                errEl.textContent = error.message;
                errEl.hidden = false;
                toast(error.message, true);
            }
        }
    });

    $("#reject-confirm-btn").addEventListener("click", async () => {
        const b = state.activeBooking;
        if (!b) return;
        const reason = $("#reject-reason").value.trim();
        const errEl = $("#reject-error");
        if (reason.length < 3) {
            errEl.textContent = "Rejection reason is required (minimum 3 characters).";
            errEl.hidden = false;
            $("#reject-reason").focus();
            return;
        }
        const btn = $("#reject-confirm-btn");
        errEl.hidden = true;
        btn.disabled = true;
        btn.textContent = "Rejecting…";
        try {
            const rejected = await api(`${OWNER_BOOKINGS_API}/${encodeURIComponent(b.id)}/reject`, "POST", {
                reason,
                version: b.version
            });
            $("#reject-dialog").close();
            setBannerNotice(`Rejected ${rejected.bookingReference}.`);
            toast(`Booking ${rejected.bookingReference} rejected.`);
            await refreshAll({clearNotice: false});
        } catch (error) {
            btn.disabled = false;
            btn.textContent = "Reject Booking";
            if (error.status === 409) {
                $("#reject-dialog").close();
                showConflictBanner(error.message, refreshAll);
                toast(error.message, true);
            } else {
                errEl.textContent = error.message;
                errEl.hidden = false;
                toast(error.message, true);
            }
        }
    });

    $("#cancel-confirm-btn").addEventListener("click", async () => {
        const b = state.activeBooking;
        if (!b) return;
        const reason = $("#cancel-reason").value.trim();
        const errEl = $("#cancel-error");
        if (reason.length < 3) {
            errEl.textContent = "Cancellation reason is required (minimum 3 characters).";
            errEl.hidden = false;
            $("#cancel-reason").focus();
            return;
        }
        const btn = $("#cancel-confirm-btn");
        errEl.hidden = true;
        btn.disabled = true;
        btn.textContent = "Cancelling…";
        try {
            const cancelled = await api(`${OWNER_BOOKINGS_API}/${encodeURIComponent(b.id)}/cancel`, "POST", {
                reason,
                version: b.version
            });
            $("#cancel-dialog").close();
            setBannerNotice(`Cancelled ${cancelled.bookingReference}. Eligible capacity was released.`);
            toast(`Booking ${cancelled.bookingReference} cancelled.`);
            await refreshAll({clearNotice: false});
        } catch (error) {
            btn.disabled = false;
            btn.textContent = "Confirm Cancellation";
            if (error.status === 409) {
                $("#cancel-dialog").close();
                showConflictBanner(error.message, refreshAll);
                toast(error.message, true);
            } else {
                errEl.textContent = error.message;
                errEl.hidden = false;
                toast(error.message, true);
            }
        }
    });
}

function handleHashSection() {
    if (location.hash === "#calendar") {
        setSidebarActive("owner-calendar");
        $("#sec-calendar")?.scrollIntoView({behavior: "smooth", block: "start"});
    } else if (location.hash === "#conflicts") {
        setSidebarActive("owner-bookings");
        $("#sec-conflicts")?.scrollIntoView({behavior: "smooth", block: "start"});
    } else {
        setSidebarActive("owner-bookings");
    }
}

initVerifiedOwnerWorkspace("owner-bookings", async () => {
    bindEvents();
    await loadOwnerEquipment();
    await refreshAll();
    handleHashSection();
    window.addEventListener("hashchange", handleHashSection);
});
