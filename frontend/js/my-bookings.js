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

function openQrHandoverModal(initialTokenData, endpointPath) {
    const dialog = make("dialog", null, "pp-dialog");
    dialog.setAttribute("aria-labelledby", "qr-dlg-title");

    let tokenData = initialTokenData;
    let remaining = Math.max(0, Number(tokenData.remainingSeconds ?? 0));
    let timerId = null;

    const title = make("h2",
        tokenData.purpose === "PICKUP" ? "Equipment Pickup QR Code" : "Equipment Return QR Code");
    title.id = "qr-dlg-title";

    const subtitle = make(
        "p",
        `Booking ${tokenData.bookingReference} · Single-use ${tokenData.purpose} token. Present this to the equipment owner during physical handover.`,
        "metadata"
    );

    const card = make("div", null, "qr-card");
    const imgWrap = make("div", null, "qr-image-wrap");
    const img = make("img", null, "qr-img");
    img.alt = `${tokenData.purpose} QR code for ${tokenData.bookingReference}`;
    imgWrap.append(img);

    const countdownEl = make("p", "", "qr-countdown");
    const tokenChip = make("div", null, "qr-token-chip");
    const tokenCode = make("code");
    const copyBtn = actionButton("Copy token", async () => {
        try {
            await navigator.clipboard.writeText(tokenData.token);
            showToast("Verification token copied for manual handover entry.");
        } catch {
            showToast("Select and copy the verification token manually.", "error");
        }
    }, "secondary btn-sm");
    tokenChip.append(tokenCode, copyBtn);

    const regenStatus = make("p", "", "metadata");

    function formatCountdown(secs) {
        if (secs <= 0) return "Token expired — click Regenerate QR Token";
        const m = Math.floor(secs / 60);
        const s = secs % 60;
        return `Expires in ${m}m ${String(s).padStart(2, "0")}s (${formatDateTime(tokenData.expiresAt)})`;
    }

    function applyToken(nextData) {
        tokenData = nextData;
        remaining = Math.max(0, Number(nextData.remainingSeconds ?? 0));
        img.src = nextData.qrPngDataUrl;
        tokenCode.textContent = nextData.token;
        countdownEl.className = remaining > 0 ? "qr-countdown" : "qr-countdown expired";
        countdownEl.textContent = formatCountdown(remaining);
    }

    applyToken(tokenData);
    timerId = setInterval(() => {
        if (remaining > 0) {
            remaining -= 1;
        }
        countdownEl.className = remaining > 0 ? "qr-countdown" : "qr-countdown expired";
        countdownEl.textContent = formatCountdown(remaining);
    }, 1000);

    card.append(imgWrap, countdownEl, tokenChip, regenStatus);

    const actions = make("div", null, "dialog-actions");
    const regenBtn = actionButton("Regenerate QR Token", async () => {
        regenBtn.disabled = true;
        regenBtn.textContent = "Regenerating…";
        regenStatus.textContent = "Revoking previous active token…";
        try {
            const fresh = await api(endpointPath, "POST", {});
            applyToken(fresh);
            regenStatus.textContent = "Fresh QR token generated; previous token revoked.";
            showToast("Generated fresh single-use QR token.");
        } catch (err) {
            regenStatus.textContent = err.message;
            showToast(err.message, "error");
        } finally {
            regenBtn.disabled = false;
            regenBtn.textContent = "Regenerate QR Token";
        }
    }, "secondary");

    const closeBtn = actionButton("Close", () => {
        clearInterval(timerId);
        dialog.close();
        dialog.remove();
    }, "primary");

    actions.append(regenBtn, closeBtn);
    dialog.append(title, subtitle, card, actions);
    dialog.addEventListener("cancel", e => {
        e.preventDefault();
        clearInterval(timerId);
        dialog.close();
        dialog.remove();
    });
    document.body.append(dialog);
    dialog.showModal();
}

function openBookingDetailModal(custody) {
    const b = custody.booking || custody;
    const dialog = make("dialog", null, "pp-dialog");
    dialog.setAttribute("aria-labelledby", "bk-dlg-title");

    const title = make("h2", `${b.equipmentName} · ${b.bookingReference}`);
    title.id = "bk-dlg-title";
    const badgeRow = make("div", null, "booking-top");
    badgeRow.style.margin = ".75rem 0";
    badgeRow.append(statusPill(b.status), make("span", `Quantity: ${b.requestedQuantity} (${b.rentalDays} days)`, "metadata"));
    if (custody.overdue) {
        badgeRow.append(make("span", `OVERDUE (${custody.daysOverdue}d)`, "badge badge-damaged"));
    }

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
    addFact("Tracking mode", custody.trackingMode || "BULK");
    addFact("Daily rate snapshot", formatInr(b.dailyRateSnapshot));
    addFact("Rental subtotal", formatInr(b.rentalSubtotal));
    addFact("Refundable deposit", formatInr(b.refundableDepositSnapshot));
    addFact("Total estimated amount", formatInr(b.totalEstimatedAmount));
    addFact("Requested at", formatDateTime(b.requestedAt));
    if (b.approvedAt) addFact("Approved at", formatDateTime(b.approvedAt));
    if (b.issuedAt) addFact("Issued at", formatDateTime(b.issuedAt));
    if (b.returnedAt) addFact("Returned at", formatDateTime(b.returnedAt));
    if (b.expiresAt) addFact("Approval deadline", formatDateTime(b.expiresAt));
    if (b.purposeNotes) addFact("Purpose notes", b.purposeNotes);
    if (b.cancellationReason) addFact("Decision / Cancellation reason", b.cancellationReason);

    const extraNodes = [];
    if (Array.isArray(custody.assignedAssets) && custody.assignedAssets.length) {
        const assetWrap = make("div", null, "reason-note");
        assetWrap.style.marginTop = ".75rem";
        assetWrap.append(make("strong", "Assigned Serialized Asset(s): "));
        assetWrap.append(make("span", custody.assignedAssets
            .map(a => a.assetCode + (a.returnStatus ? ` [${a.returnStatus}]` : ""))
            .join(", ")));
        extraNodes.push(assetWrap);
    }

    if (custody.returnInspection) {
        const insp = custody.returnInspection;
        const inspBox = make("div", null, "reason-note");
        inspBox.style.marginTop = ".75rem";
        inspBox.append(
            make("strong", `Return Inspection: ${insp.overallCondition} (Good: ${insp.goodQuantity}, Damaged/Maint: ${insp.damagedQuantity + insp.maintenanceQuantity})`),
            make("p", `Notes: ${insp.inspectionNotes}`)
        );
        if (insp.damageDetails) {
            inspBox.append(make("p", `Damage report: ${insp.damageDetails}`));
        }
        if (insp.maintenanceRecordId) {
            inspBox.append(make("p", `Linked maintenance ticket #${insp.maintenanceRecordId}`));
        }
        extraNodes.push(inspBox);
    }

    if (Array.isArray(custody.custodyEvents) && custody.custodyEvents.length) {
        const timelineWrap = make("div", null, "custody-timeline");
        timelineWrap.append(make("strong", "Custody timeline"));
        for (const ev of custody.custodyEvents) {
            const evEl = make("div", null, "custody-event");
            evEl.append(
                make("strong", `${ev.eventType} · ${formatDateTime(ev.createdAt)}`),
                make("span", `${ev.details} (by ${ev.actorName})`, "metadata")
            );
            timelineWrap.append(evEl);
        }
        extraNodes.push(timelineWrap);
    }

    const actions = make("div", null, "dialog-actions");
    actions.append(
        link("View Equipment", `/equipment.html?id=${encodeURIComponent(b.equipmentId)}`, "secondary"),
        actionButton("Close", () => {
            dialog.close();
            dialog.remove();
        }, "primary")
    );
    dialog.append(title, badgeRow, dl, ...extraNodes, actions);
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
    const isOverdue = b.status === "ISSUED" && b.endDate < todayIst;
    if (isOverdue) {
        top.append(make("span", "OVERDUE — RETURN NOW", "badge badge-damaged"));
    }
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
    } else if (b.status === "CONFIRMED") {
        meta.append(make("p", `Confirmed pickup: ${b.startDate} at ${b.equipmentLocation || "Owner campus lab"}. Generate your single-use Pickup QR at handover.`, "metadata"));
    } else if (b.status === "ISSUED") {
        meta.append(make(
            "p",
            `Picked up ${formatDateTime(b.issuedAt)} · Expected return by ${b.endDate}. Present your Return QR for inspection.`,
            isOverdue ? "dialog-error" : "metadata"
        ));
    } else if (b.status === "RETURNED") {
        meta.append(make("p", `Returned & inspected ${formatDateTime(b.returnedAt)}.`, "metadata"));
    }
    if (b.cancellationReason) {
        meta.append(make("p", `Reason: ${b.cancellationReason}`, "reason-note"));
    }

    const actions = make("div", null, "booking-card-actions");
    if (b.status === "CONFIRMED" && b.endDate > todayIst) {
        const pickupQrBtn = make("button", "Show Pickup QR", "primary");
        pickupQrBtn.type = "button";
        pickupQrBtn.dataset.action = "pickup-qr";
        actions.append(pickupQrBtn);
    } else if (b.status === "ISSUED") {
        const returnQrBtn = make("button", "Show Return QR", "primary");
        returnQrBtn.type = "button";
        returnQrBtn.dataset.action = "return-qr";
        actions.append(returnQrBtn);
    }

    const detailBtn = make("button", b.status === "RETURNED" ? "Custody & Inspection" : "View details", "secondary");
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
    const [allRes, pendRes, confRes, cancRes, retRes, overdueRes] = await Promise.all([
        api(BOOKINGS_API + "?size=1"),
        api(BOOKINGS_API + "?status=PENDING&size=1"),
        api(BOOKINGS_API + "?status=CONFIRMED&size=1"),
        api(BOOKINGS_API + "?status=CANCELLED&size=1"),
        api(BOOKINGS_API + "?status=RETURNED&size=1"),
        api(BOOKINGS_API + "/overdue-summary").catch(() => ({overdueCount: 0}))
    ]);
    $("#kpi-total").textContent = String(allRes.totalElements || 0);
    $("#kpi-pending").textContent = String(pendRes.totalElements || 0);
    $("#kpi-confirmed").textContent = String(confRes.totalElements || 0);
    $("#kpi-cancelled").textContent = String(cancRes.totalElements || 0);
    $("#kpi-returned").textContent = String(retRes.totalElements || 0);

    const overdueBanner = $("#student-overdue-banner");
    const overdueCount = Number(overdueRes?.overdueCount || 0);
    if (overdueBanner) {
        if (overdueCount > 0) {
            overdueBanner.replaceChildren(
                make("strong", `Overdue Equipment Alert (${overdueCount})`),
                make("span", "One or more issued rentals are past their expected return date. Generate your single-use Return QR and hand the equipment back to the owner.")
            );
            overdueBanner.hidden = false;
        } else {
            overdueBanner.hidden = true;
        }
    }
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
                const custody = await api(`${BOOKINGS_API}/${encodeURIComponent(bookingId)}/custody`);
                openBookingDetailModal(custody);
            } catch (error) {
                showToast(error.message, "error");
            } finally {
                btn.disabled = false;
            }
            return;
        }

        if (actionType === "pickup-qr" || actionType === "return-qr") {
            const endpoint = actionType === "pickup-qr"
                ? `${BOOKINGS_API}/${encodeURIComponent(bookingId)}/pickup-token`
                : `${BOOKINGS_API}/${encodeURIComponent(bookingId)}/return-token`;
            const prevLabel = btn.textContent;
            btn.disabled = true;
            btn.textContent = "Generating QR…";
            try {
                const tokenResp = await api(endpoint, "POST", {});
                openQrHandoverModal(tokenResp, endpoint);
            } catch (error) {
                showToast(error.message, "error");
                showNotice(error.message, true);
            } finally {
                btn.disabled = false;
                btn.textContent = prevLabel;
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
