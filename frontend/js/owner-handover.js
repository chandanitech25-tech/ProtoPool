import {api} from "./api.js";
import {
    BOOKINGS_API,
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
    showConflictBanner,
    toast,
    wireModalReturnFocus
} from "./owner-shell.js";

const HANDOVER_API = "/api/v1/owner/handover";
const OWNER_BOOKINGS_API = "/api/v1/owner/bookings";

const state = {
    verifiedPreview: null,
    verifiedTokenRaw: "",
    seqWorkspace: 0,
    seqVerify: 0,
    ctrlWorkspace: null,
    ctrlVerify: null,
    mediaStream: null,
    scanTimer: null
};

function stopCameraScanner() {
    if (state.scanTimer) {
        clearInterval(state.scanTimer);
        state.scanTimer = null;
    }
    if (state.mediaStream) {
        for (const track of state.mediaStream.getTracks()) {
            track.stop();
        }
        state.mediaStream = null;
    }
    const video = $("#hv-video");
    video.hidden = true;
    video.srcObject = null;
    $("#hv-start-cam").hidden = false;
    $("#hv-stop-cam").hidden = true;
}

async function startCameraScanner() {
    const statusEl = $("#hv-cam-status");
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
        statusEl.textContent = "Camera API is unavailable in this browser context. Paste the student's verification token below.";
        return;
    }
    try {
        const stream = await navigator.mediaDevices.getUserMedia({video: {facingMode: "environment"}});
        state.mediaStream = stream;
        const video = $("#hv-video");
        video.srcObject = stream;
        video.hidden = false;
        await video.play();
        $("#hv-start-cam").hidden = true;
        $("#hv-stop-cam").hidden = false;

        if ("BarcodeDetector" in window) {
            const detector = new window.BarcodeDetector({formats: ["qr_code"]});
            statusEl.textContent = "Point the camera at the student's ProtoPool QR code…";
            state.scanTimer = setInterval(async () => {
                if (!state.mediaStream || video.readyState < 2) return;
                try {
                    const codes = await detector.detect(video);
                    if (codes.length && codes[0].rawValue) {
                        const scanned = codes[0].rawValue.trim();
                        stopCameraScanner();
                        statusEl.textContent = "QR scanned! Verifying token with server…";
                        $("#hv-token-input").value = scanned;
                        await verifyToken(scanned);
                    }
                } catch {
                    // Ignore transient frame decode failure
                }
            }, 350);
        } else {
            statusEl.textContent = "Camera preview active, but native BarcodeDetector QR decoding is unsupported here. Enter token manually below.";
        }
    } catch {
        statusEl.textContent = "Camera permission denied or no camera available. Use manual verification token fallback below.";
    }
}

async function verifyToken(rawToken) {
    const token = (rawToken || "").trim();
    const errEl = $("#hv-verify-error");
    errEl.hidden = true;
    errEl.textContent = "";

    if (!token) {
        errEl.textContent = "Enter or scan a student QR verification token first.";
        errEl.hidden = false;
        return;
    }

    if (state.ctrlVerify) state.ctrlVerify.abort();
    state.ctrlVerify = new AbortController();
    const rev = ++state.seqVerify;

    const btn = $("#hv-verify-btn");
    btn.disabled = true;
    btn.textContent = "Verifying…";

    try {
        const preview = await api(`${HANDOVER_API}/verify-token`, "POST", {token}, {
            signal: state.ctrlVerify.signal
        });
        if (rev !== state.seqVerify) return;
        state.verifiedPreview = preview;
        state.verifiedTokenRaw = token;
        $("#hv-clear-preview").hidden = false;
        renderVerifiedPreview(preview);
        toast(`Verified ${preview.tokenPurpose} token for ${preview.booking.bookingReference}.`);
        await loadWorkspace({clearNotice: false});
    } catch (error) {
        if (error.name === "AbortError") return;
        state.verifiedPreview = null;
        state.verifiedTokenRaw = "";
        errEl.textContent = error.message;
        errEl.hidden = false;
        resetPreviewPlaceholder();
        toast(error.message, true);
    } finally {
        btn.disabled = false;
        btn.textContent = "Verify QR / Token";
    }
}

function resetPreviewPlaceholder() {
    $("#hv-clear-preview").hidden = true;
    const box = $("#hv-preview");
    box.className = "empty-panel";
    box.replaceChildren(
        make("strong", "Step 1: Verify Student QR Token"),
        make("p", "Verification previews the booking, student details, and physical inventory without auto-issuing. Review details and confirm explicitly in Step 2.", "metadata")
    );
}

function renderVerifiedPreview(preview) {
    const box = $("#hv-preview");
    const b = preview.booking;
    box.className = "panel";

    const head = make("div", null, "booking-top");
    head.append(
        make("span", preview.tokenPurpose === "PICKUP" ? "VERIFIED PICKUP" : "VERIFIED RETURN", "badge badge-available"),
        make("span", b.bookingReference, "booking-ref"),
        statusPill(b.status),
        make("span", `Tracking: ${preview.trackingMode}`, "badge badge-slate")
    );
    if (preview.overdue) {
        head.append(make("span", `OVERDUE (${preview.daysOverdue}d)`, "badge badge-damaged"));
    }

    const summary = make("div", null, "stack");
    summary.style.marginTop = ".65rem";
    summary.append(
        make("strong", `${b.equipmentName} · Qty ${b.requestedQuantity}`),
        make("p", `Student: ${b.studentName}` + (b.studentInstitution ? ` (${b.studentInstitution})` : ""), "metadata"),
        make("p", `Window: ${b.startDate} → ${b.endDate} · Token ${preview.tokenHint} expires ${formatDateTime(preview.tokenExpiresAt)}`, "metadata")
    );

    if (preview.tokenPurpose === "PICKUP") {
        const form = buildIssueConfirmationForm(preview);
        box.replaceChildren(head, summary, form);
    } else {
        const form = buildReturnInspectionForm(preview);
        box.replaceChildren(head, summary, form);
    }
}

function buildIssueConfirmationForm(preview) {
    const b = preview.booking;
    const form = make("form", null, "stack");
    form.style.marginTop = ".85rem";
    form.id = "hv-issue-form";

    const assets = Array.isArray(preview.eligibleAssets) ? preview.eligibleAssets : [];
    const mustSelectAll = preview.trackingMode === "SERIALIZED";
    if (assets.length > 0 && preview.trackingMode !== "BULK") {
        const labelText = mustSelectAll
            ? `Select exact ${b.requestedQuantity} serialized physical asset(s) to issue`
            : `Select up to ${b.requestedQuantity} serialized asset(s) (remaining units issued as unserialized stock)`;
        const assetHeader = make("strong", labelText);
        const list = make("div", null, "asset-checklist");
        list.id = "hv-issue-assets";
        for (const a of assets) {
            const row = make("div", null, "asset-check-item");
            const lbl = make("label");
            const cb = make("input");
            cb.type = "checkbox";
            cb.value = String(a.assetId);
            cb.name = "assetIds";
            lbl.append(cb, make("span", a.assetCode + (a.serialNumber ? ` (${a.serialNumber})` : "")));
            row.append(lbl, make("span", a.condition, "badge badge-slate"));
            list.append(row);
        }
        form.append(assetHeader, list);
    } else if (mustSelectAll) {
        form.append(make("p", "No AVAILABLE serialized assets exist for this equipment. Register assets first in Inventory Management.", "dialog-error"));
    }

    const notesLabel = make("label", "Issue handover notes (optional)", "field");
    const notesInput = make("input");
    notesInput.type = "text";
    notesInput.id = "hv-issue-notes";
    notesInput.maxLength = 500;
    notesInput.placeholder = "e.g. Cables, battery charger, and calibration card verified.";
    notesLabel.append(notesInput);

    const errEl = make("p", "", "dialog-error");
    errEl.id = "hv-issue-error";
    errEl.hidden = true;

    const submitBtn = make("button", "Confirm & Issue Equipment", "primary");
    submitBtn.type = "submit";
    submitBtn.id = "hv-confirm-issue";

    form.append(notesLabel, errEl, submitBtn);

    form.addEventListener("submit", async e => {
        e.preventDefault();
        errEl.hidden = true;
        const selectedIds = Array.from(form.querySelectorAll("input[name='assetIds']:checked"))
            .map(el => Number(el.value));
        if (mustSelectAll && selectedIds.length !== b.requestedQuantity) {
            errEl.textContent = `Select exactly ${b.requestedQuantity} serialized physical asset(s) before issuing.`;
            errEl.hidden = false;
            return;
        }
        if (selectedIds.length > b.requestedQuantity) {
            errEl.textContent = `Cannot select more than ${b.requestedQuantity} asset(s).`;
            errEl.hidden = false;
            return;
        }

        submitBtn.disabled = true;
        submitBtn.textContent = "Issuing hardware…";
        try {
            const custody = await api(`${OWNER_BOOKINGS_API}/${encodeURIComponent(b.id)}/issue`, "POST", {
                token: state.verifiedTokenRaw,
                assetIds: selectedIds,
                notes: notesInput.value.trim() || null,
                version: b.version
            });
            state.verifiedPreview = null;
            state.verifiedTokenRaw = "";
            $("#hv-token-input").value = "";
            resetPreviewPlaceholder();
            setBannerNotice(`Issued ${custody.booking.bookingReference} (${custody.booking.requestedQuantity} unit(s)) to student custody.`);
            toast(`Issued ${custody.booking.bookingReference}.`);
            await loadWorkspace({clearNotice: false});
        } catch (error) {
            submitBtn.disabled = false;
            submitBtn.textContent = "Confirm & Issue Equipment";
            if (error.status === 409) {
                showConflictBanner(error.message, () => loadWorkspace());
            }
            errEl.textContent = error.message;
            errEl.hidden = false;
            toast(error.message, true);
        }
    });

    return form;
}

function buildReturnInspectionForm(preview) {
    const b = preview.booking;
    const form = make("form", null, "stack");
    form.style.marginTop = ".85rem";
    form.id = "hv-return-form";

    const condLabel = make("label", "Mandatory inspection condition", "field");
    const condSelect = make("select");
    condSelect.id = "hv-ret-condition";
    for (const [val, txt] of [
        ["GOOD", "Good condition — restore all stock to AVAILABLE"],
        ["FAIR", "Fair wear — functional, restore to AVAILABLE"],
        ["DAMAGED", "Damaged — quarantine & report damage"],
        ...(b.requestedQuantity > 1 ? [["PARTIAL_DAMAGE", "Partial damage — split good & damaged units"]] : [])
    ]) {
        const opt = el("option", txt);
        opt.value = val;
        condSelect.append(opt);
    }
    condLabel.append(condSelect);

    const damageWrap = make("div", null, "stack");
    damageWrap.id = "hv-ret-damage-wrap";
    damageWrap.hidden = true;

    const dmgQtyLabel = make("label", `Damaged units count (1 to ${b.requestedQuantity})`, "field");
    const dmgQtyInput = make("input");
    dmgQtyInput.type = "number";
    dmgQtyInput.id = "hv-ret-damaged-qty";
    dmgQtyInput.min = "1";
    dmgQtyInput.max = String(b.requestedQuantity);
    dmgQtyInput.value = String(b.requestedQuantity);
    dmgQtyLabel.append(dmgQtyInput);

    const dmgDetailsLabel = make("label", "Damage description (required when damaged)", "field");
    const dmgDetailsInput = make("textarea");
    dmgDetailsInput.id = "hv-ret-damage-details";
    dmgDetailsInput.rows = 2;
    dmgDetailsInput.maxLength = 1000;
    dmgDetailsInput.placeholder = "Describe physical damage, missing parts, or electrical fault…";
    dmgDetailsLabel.append(dmgDetailsInput);

    const maintCheckWrap = make("label", null, "check");
    const maintCheck = make("input");
    maintCheck.type = "checkbox";
    maintCheck.id = "hv-ret-maint";
    maintCheck.checked = true;
    maintCheckWrap.append(maintCheck, make("span", "Automatically create OPEN maintenance record in Maintenance Center"));

    damageWrap.append(dmgQtyLabel, dmgDetailsLabel, maintCheckWrap);

    const assigned = Array.isArray(preview.assignedAssets) ? preview.assignedAssets : [];
    if (assigned.length > 0) {
        const assetList = make("div", null, "asset-checklist");
        assetList.id = "hv-ret-assets";
        assetList.append(make("strong", "Assigned serialized assets being returned"));
        for (const a of assigned) {
            const row = make("div", null, "asset-check-item");
            const lbl = make("label");
            const cb = make("input");
            cb.type = "checkbox";
            cb.value = String(a.assetId);
            cb.name = "damagedAssetIds";
            cb.disabled = true;
            lbl.append(cb, make("span", `Mark ${a.assetCode} damaged` + (a.serialNumber ? ` (${a.serialNumber})` : "")));
            row.append(lbl, make("span", "ISSUED", "badge badge-sky"));
            assetList.append(row);
        }
        damageWrap.append(assetList);
    }

    const notesLabel = make("label", "Mandatory inspection notes (minimum 3 characters)", "field");
    const notesInput = make("textarea");
    notesInput.id = "hv-ret-notes";
    notesInput.rows = 2;
    notesInput.maxLength = 1000;
    notesInput.required = true;
    notesInput.placeholder = "Verify enclosure, ports, accessories, power rails, and sensors…";
    notesLabel.append(notesInput);

    const errEl = make("p", "", "dialog-error");
    errEl.id = "hv-ret-error";
    errEl.hidden = true;

    const submitBtn = make("button", "Confirm Return & Inspection", "primary");
    submitBtn.type = "submit";
    submitBtn.id = "hv-confirm-return";

    condSelect.addEventListener("change", () => {
        const isDamaged = condSelect.value === "DAMAGED" || condSelect.value === "PARTIAL_DAMAGE";
        damageWrap.hidden = !isDamaged;
        if (condSelect.value === "DAMAGED") {
            dmgQtyInput.value = String(b.requestedQuantity);
        } else if (condSelect.value === "PARTIAL_DAMAGE") {
            dmgQtyInput.value = "1";
        }
        for (const cb of form.querySelectorAll("input[name='damagedAssetIds']")) {
            cb.disabled = !isDamaged;
            if (!isDamaged) cb.checked = false;
            else if (condSelect.value === "DAMAGED" && assigned.length === b.requestedQuantity) cb.checked = true;
        }
    });

    form.append(condLabel, damageWrap, notesLabel, errEl, submitBtn);

    form.addEventListener("submit", async e => {
        e.preventDefault();
        errEl.hidden = true;
        const cond = condSelect.value;
        const notes = notesInput.value.trim();
        if (notes.length < 3) {
            errEl.textContent = "Mandatory inspection notes must be at least 3 characters.";
            errEl.hidden = false;
            notesInput.focus();
            return;
        }
        const isDamaged = cond === "DAMAGED" || cond === "PARTIAL_DAMAGE";
        const damagedQty = isDamaged ? Number(dmgQtyInput.value) : 0;
        const dmgDetails = dmgDetailsInput.value.trim();
        if (isDamaged && dmgDetails.length < 3) {
            errEl.textContent = "Damage details are required (minimum 3 characters).";
            errEl.hidden = false;
            dmgDetailsInput.focus();
            return;
        }

        const damagedSet = new Set(
            Array.from(form.querySelectorAll("input[name='damagedAssetIds']:checked")).map(el => Number(el.value))
        );
        const assetOutcomes = assigned.map(a => ({
            assetId: a.assetId,
            damaged: isDamaged && (cond === "DAMAGED" || damagedSet.has(a.assetId)),
            condition: null,
            notes
        }));

        submitBtn.disabled = true;
        submitBtn.textContent = "Completing inspection…";
        try {
            const custody = await api(`${OWNER_BOOKINGS_API}/${encodeURIComponent(b.id)}/return`, "POST", {
                token: state.verifiedTokenRaw,
                condition: cond,
                damagedQuantity: damagedQty,
                inspectionNotes: notes,
                damageDetails: isDamaged ? dmgDetails : null,
                createMaintenanceTicket: isDamaged ? maintCheck.checked : false,
                assetOutcomes,
                version: b.version
            });
            state.verifiedPreview = null;
            state.verifiedTokenRaw = "";
            $("#hv-token-input").value = "";
            resetPreviewPlaceholder();
            setBannerNotice(`Completed return inspection for ${custody.booking.bookingReference} (${cond}).`);
            toast(`Return completed for ${custody.booking.bookingReference}.`);
            await loadWorkspace({clearNotice: false});
        } catch (error) {
            submitBtn.disabled = false;
            submitBtn.textContent = "Confirm Return & Inspection";
            if (error.status === 409) {
                showConflictBanner(error.message, () => loadWorkspace());
            }
            errEl.textContent = error.message;
            errEl.hidden = false;
            toast(error.message, true);
        }
    });

    return form;
}

function buildBookingCard(b, mode) {
    const card = make("article", null, "booking-item-card");
    const thumb = make("div", null, "booking-thumb");
    renderEquipmentImage(thumb, b.equipmentId, b.equipmentName, b.imageKey);

    const meta = make("div", null, "booking-meta");
    const top = make("div", null, "booking-top");
    top.append(make("span", b.bookingReference, "booking-ref"), statusPill(b.status));
    const todayIst = istTodayString();
    if (b.status === "ISSUED" && b.endDate < todayIst) {
        top.append(make("span", "OVERDUE", "badge badge-damaged"));
    }

    const heading = make("h3");
    heading.append(link(b.equipmentName, `/equipment.html?id=${encodeURIComponent(b.equipmentId)}`));
    meta.append(
        top,
        heading,
        make("p", `Student: ${b.studentName}` + (b.studentInstitution ? ` (${b.studentInstitution})` : ""), "metadata"),
        make("p", `${b.startDate} → ${b.endDate} · Qty ${b.requestedQuantity} · Total ${formatInr(b.totalEstimatedAmount)}`, "metadata")
    );
    if (b.issuedAt) {
        meta.append(make("p", `Issued ${formatDateTime(b.issuedAt)}` + (b.returnedAt ? ` · Returned ${formatDateTime(b.returnedAt)}` : ""), "metadata"));
    }

    const actions = make("div", null, "booking-card-actions");
    const inspectBtn = make("button", "Custody & Inspection", "secondary btn-sm");
    inspectBtn.type = "button";
    inspectBtn.addEventListener("click", () => openCustodyModal(b.id, inspectBtn));
    actions.append(inspectBtn);
    if (mode === "pickup" || mode === "issued") {
        const focusBtn = make("button", mode === "pickup" ? "Verify Pickup QR" : "Verify Return QR", "primary btn-sm");
        focusBtn.type = "button";
        focusBtn.addEventListener("click", () => {
            $("#sec-scanner").scrollIntoView({behavior: "smooth", block: "start"});
            $("#hv-token-input").focus();
        });
        actions.append(focusBtn);
    }

    card.append(thumb, meta, actions);
    return card;
}

async function openCustodyModal(bookingId, opener) {
    const body = $("#custody-dialog-body");
    body.replaceChildren(make("p", "Loading custody details…", "metadata"));
    openModal($("#custody-dialog"), opener);

    try {
        const c = await api(`${BOOKINGS_API}/${encodeURIComponent(bookingId)}/custody`);
        const b = c.booking;
        const grid = make("dl", null, "meta-grid");
        const rows = [
            ["Reference", b.bookingReference],
            ["Status", b.status + (c.overdue ? ` (OVERDUE ${c.daysOverdue}d)` : "")],
            ["Equipment", b.equipmentName],
            ["Tracking mode", c.trackingMode],
            ["Student", b.studentName + (b.studentInstitution ? ` (${b.studentInstitution})` : "")],
            ["Window", `${b.startDate} → ${b.endDate}`],
            ["Issued at", formatDateTime(b.issuedAt)],
            ["Returned at", formatDateTime(b.returnedAt)]
        ];
        for (const [k, v] of rows) {
            const cell = make("div", null, "meta-item");
            cell.append(make("dt", k), make("dd", v));
            grid.append(cell);
        }
        const nodes = [grid];

        if (Array.isArray(c.assignedAssets) && c.assignedAssets.length) {
            const assetLine = c.assignedAssets.map(a =>
                a.assetCode + (a.returnStatus ? ` -> ${a.returnStatus} (${a.returnCondition || ""})` : " (ISSUED)")
            ).join(", ");
            nodes.push(make("p", `Assigned physical assets: ${assetLine}`, "reason-note"));
        }

        if (c.returnInspection) {
            const i = c.returnInspection;
            nodes.push(make(
                "p",
                `Inspection: ${i.overallCondition} · Good ${i.goodQuantity}, Damaged/Maint ${i.damagedQuantity + i.maintenanceQuantity} · Notes: ${i.inspectionNotes}` +
                (i.maintenanceRecordId ? ` · Maintenance Ticket #${i.maintenanceRecordId}` : ""),
                "reason-note"
            ));
        }

        if (Array.isArray(c.custodyEvents) && c.custodyEvents.length) {
            const timeline = make("div", null, "custody-timeline");
            timeline.append(make("strong", "Custody timeline"));
            for (const ev of c.custodyEvents) {
                const item = make("div", null, "custody-event");
                item.append(
                    make("strong", `${ev.eventType} · ${formatDateTime(ev.createdAt)}`),
                    make("span", `${ev.details} (${ev.actorName})`, "metadata")
                );
                timeline.append(item);
            }
            nodes.push(timeline);
        }

        body.replaceChildren(...nodes);
    } catch (error) {
        body.replaceChildren(make("p", error.message, "dialog-error"));
    }
}

async function loadWorkspace({clearNotice = true} = {}) {
    clearConflictBanner();
    if (clearNotice) setBannerNotice("");

    if (state.ctrlWorkspace) state.ctrlWorkspace.abort();
    state.ctrlWorkspace = new AbortController();
    const rev = ++state.seqWorkspace;

    try {
        const data = await api(`${HANDOVER_API}/workspace`, "GET", undefined, {
            signal: state.ctrlWorkspace.signal
        });
        if (rev !== state.seqWorkspace) return;

        $("#hv-kpi-pickups").textContent = String(data.counts.upcomingPickupsCount ?? 0);
        $("#hv-kpi-issued").textContent = String(data.counts.activeIssuedCount ?? 0);
        $("#hv-kpi-overdue").textContent = String(data.counts.overdueCount ?? 0);
        $("#hv-kpi-returned").textContent = String(data.counts.returnedCount ?? 0);

        const overdueBadge = $("#hv-overdue-badge");
        overdueBadge.textContent = `${data.overdueRentals.length} overdue`;
        overdueBadge.className = data.overdueRentals.length > 0 ? "badge badge-damaged" : "badge badge-available";

        const overdueEl = $("#hv-overdue-list");
        if (!data.overdueRentals.length) {
            overdueEl.replaceChildren(make("p", "No overdue issued rentals.", "metadata"));
        } else {
            overdueEl.replaceChildren(...data.overdueRentals.map(o => {
                const card = make("article", null, "conflict-card");
                const head = make("div", null, "conflict-head");
                head.append(
                    make("span", `${o.daysOverdue} day(s) OVERDUE`, "badge badge-damaged"),
                    make("span", o.bookingReference, "booking-ref")
                );
                card.append(
                    head,
                    make("strong", `${o.equipmentName} — Student: ${o.studentName} · Qty ${o.requestedQuantity}`),
                    make("p", `Expected return: ${o.endDate} · Issued: ${formatDateTime(o.issuedAt)}` +
                        (o.assignedAssetCodes.length ? ` · Assets: ${o.assignedAssetCodes.join(", ")}` : ""), "metadata")
                );
                const btn = make("button", "Inspect Custody / Verify Return QR", "secondary btn-sm");
                btn.type = "button";
                btn.addEventListener("click", () => openCustodyModal(o.bookingId, btn));
                card.append(btn);
                return card;
            }));
        }

        const renderSectionList = (selector, items, emptyText, mode) => {
            const container = $(selector);
            if (!items.length) {
                container.replaceChildren(make("div", emptyText, "empty-panel"));
            } else {
                container.replaceChildren(...items.map(b => buildBookingCard(b, mode)));
            }
        };

        renderSectionList("#hv-pickups-list", data.upcomingPickups, "No CONFIRMED pickups waiting.", "pickup");
        renderSectionList("#hv-issued-list", data.activeIssued, "No equipment currently in student custody.", "issued");
        renderSectionList("#hv-returned-list", data.recentReturned, "No completed return inspections yet.", "returned");

        const eventsEl = $("#hv-events-list");
        if (!data.recentCustodyEvents.length) {
            eventsEl.replaceChildren(make("p", "No custody events logged yet.", "metadata"));
        } else {
            eventsEl.replaceChildren(...data.recentCustodyEvents.map(ev => {
                const item = make("div", null, "custody-event");
                item.append(
                    make("strong", `${ev.eventType} · ${formatDateTime(ev.createdAt)}`),
                    make("span", `${ev.details} (Actor: ${ev.actorName})`, "metadata")
                );
                return item;
            }));
        }
    } catch (error) {
        if (error.name === "AbortError") return;
        setBannerNotice(error.message, true);
    }
}

function bindEvents() {
    const dlg = $("#custody-dialog");
    bindModalControls(dlg);
    wireModalReturnFocus(dlg);

    $("#hv-refresh-btn").addEventListener("click", () => loadWorkspace());
    $("#hv-start-cam").addEventListener("click", startCameraScanner);
    $("#hv-stop-cam").addEventListener("click", () => {
        stopCameraScanner();
        $("#hv-cam-status").textContent = "Camera stopped.";
    });
    $("#hv-clear-preview").addEventListener("click", () => {
        state.verifiedPreview = null;
        state.verifiedTokenRaw = "";
        $("#hv-token-input").value = "";
        $("#hv-verify-error").hidden = true;
        resetPreviewPlaceholder();
    });
    $("#hv-verify-form").addEventListener("submit", e => {
        e.preventDefault();
        verifyToken($("#hv-token-input").value);
    });
}

window.addEventListener("pagehide", stopCameraScanner);

initVerifiedOwnerWorkspace("owner-handover", async () => {
    bindEvents();
    await loadWorkspace();
});
