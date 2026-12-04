import {api} from "./api.js";
import {downloadServerCsv} from "./csv-export.js";
import {
    $, bindModalControls, clearConflictBanner, el, formatDateTime, initVerifiedOwnerWorkspace,
    inr, openModal, setBannerNotice, showConflictBanner, statusBadge, toast,
    wireModalReturnFocus
} from "./owner-shell.js";

const INV_API = "/api/v1/owner/inventory";
const MAINT_API = "/api/v1/owner/maintenance";

const state = {
    summary: null,
    inventories: [],
    page: {items: [], page: 0, size: 12, totalPages: 0, totalElements: 0},
    pageNum: 0,
    activeRecord: null,
    createDetail: null
};

function renderKpis() {
    const s = state.summary;
    const grid = $("#maint-kpis");
    if (!s || !grid) return;

    const cards = [
        {label: "Open requests", value: s.openCount, sub: "Awaiting work start", cls: s.openCount > 0 ? "kpi-card warn" : "kpi-card"},
        {label: "In-progress repairs", value: s.inProgressCount, sub: "Active technician work", cls: "kpi-card"},
        {label: "Completed", value: s.completedCount, sub: "Restored to available", cls: "kpi-card accent"},
        {label: "Retired", value: s.retiredCount, sub: "Moved out of active fleet", cls: "kpi-card muted-card"},
        {label: "Cancelled", value: s.cancelledCount, sub: "Restored to source bucket", cls: "kpi-card muted-card"},
        {label: "Units in maintenance", value: s.activeUnitsInMaintenance, sub: "Unavailable for bookings", cls: "kpi-card"},
        {label: "Actual spend", value: inr.format(s.totalMaintenanceCost || 0), sub: `Currency: ${s.currency || "INR"}`, cls: "kpi-card accent"}
    ];

    grid.replaceChildren(...cards.map(c => {
        const box = el("article", null, c.cls);
        box.append(
            el("div", c.label, "kpi-label"),
            el("div", String(c.value), "kpi-value"),
            el("div", c.sub, "kpi-sub")
        );
        return box;
    }));
}

function renderEquipmentFilters() {
    const filterSel = $("#maint-equipment");
    const createSel = $("#form-create-maint").elements.equipmentId;
    const prevFilter = filterSel.value;
    const prevCreate = createSel.value;

    filterSel.replaceChildren(new Option("All equipment", ""));
    createSel.replaceChildren();

    for (const inv of state.inventories) {
        filterSel.add(new Option(inv.equipmentName, inv.equipmentId));
        createSel.add(new Option(`${inv.equipmentName} (${inv.trackingMode} · Avail ${inv.availableQuantity}, Dmg ${inv.damagedQuantity})`, inv.equipmentId));
    }

    if (prevFilter) filterSel.value = prevFilter;
    if (prevCreate && state.inventories.some(i => String(i.equipmentId) === prevCreate)) {
        createSel.value = prevCreate;
    } else if (state.inventories.length) {
        createSel.value = String(state.inventories[0].equipmentId);
    }
    $("#open-create-maint").disabled = !state.inventories.length;
}

function renderBreakdownTable() {
    const wrap = $("#maint-equipment-breakdown");
    const map = state.summary?.byEquipment || {};
    const entries = Object.values(map);
    if (!entries.length) {
        wrap.replaceChildren(el("div", "No maintenance history recorded yet.", "empty-state"));
        return;
    }

    const table = el("table", null, "data-table");
    table.innerHTML = `<thead><tr>
        <th>Equipment</th><th>Total Tickets</th><th>Active</th><th>Units in Maint.</th><th>Completed</th><th>Retired</th><th>Cancelled</th><th>Spend (INR)</th>
    </tr></thead><tbody></tbody>`;
    const tbody = table.querySelector("tbody");
    for (const row of entries) {
        const tr = document.createElement("tr");
        tr.append(
            el("td", row.equipmentName),
            el("td", String(row.totalRecords), "num"),
            el("td", String(row.activeRecords), "num"),
            el("td", String(row.activeUnitsInMaintenance), "num"),
            el("td", String(row.completedCount), "num"),
            el("td", String(row.retiredCount), "num"),
            el("td", String(row.cancelledCount), "num"),
            el("td", inr.format(row.totalCost || 0), "num")
        );
        tbody.append(tr);
    }
    wrap.replaceChildren(table);
}

function createActionBtn(label, cls, handler) {
    const btn = el("button", label, cls);
    btn.type = "button";
    btn.addEventListener("click", () => handler(btn));
    return btn;
}

function renderTickets() {
    const host = $("#maint-list");
    const items = state.page.items || [];
    if (!items.length) {
        host.replaceChildren(el("div", "No maintenance requests match the active filters.", "empty-state"));
        return;
    }

    host.replaceChildren(...items.map(rec => {
        const card = el("article", null, "ticket-card");
        const head = el("header");
        const titleBox = el("div");
        const subtitle = rec.assetCode ? `Asset ${rec.assetCode} · 1 unit` : `${rec.quantity} bulk unit(s)`;
        titleBox.append(el("h3", `#${rec.id} · ${rec.equipmentName}`), el("div", `${subtitle} · From ${rec.sourceStatus}`, "kpi-sub"));
        head.append(titleBox, statusBadge(rec.status));

        const issue = el("p", rec.issueDescription);
        const notes = rec.resolutionNotes ? el("p", `Notes: ${rec.resolutionNotes}`, "kpi-sub") : null;

        const meta = el("div", null, "ticket-meta");
        meta.append(
            el("span", `Cost: ${rec.maintenanceCost != null ? inr.format(rec.maintenanceCost) : "Not recorded"}`),
            el("span", `Condition: ${rec.equipmentCondition || "—"}`),
            el("span", `Reported by: ${rec.reportedByName}`),
            el("span", `Reported: ${formatDateTime(rec.reportedAt)}`)
        );
        if (rec.startedAt) meta.append(el("span", `Started: ${formatDateTime(rec.startedAt)}`));
        if (rec.completedAt) meta.append(el("span", `Closed by ${rec.completedByName || "Owner"} · ${formatDateTime(rec.completedAt)}`));

        const actions = el("div", null, "actions");
        if (rec.status === "OPEN") {
            actions.append(
                createActionBtn("Start repair", "primary btn-sm", btn => openLifecycleModal("#modal-maint-start", rec, btn)),
                createActionBtn("Update progress", "secondary btn-sm", btn => openLifecycleModal("#modal-maint-progress", rec, btn)),
                createActionBtn("Complete repair", "secondary btn-sm", btn => openLifecycleModal("#modal-maint-complete", rec, btn)),
                createActionBtn("Retire unit", "quiet btn-sm", btn => openLifecycleModal("#modal-maint-retire", rec, btn)),
                createActionBtn("Cancel request", "quiet btn-sm", btn => openLifecycleModal("#modal-maint-cancel", rec, btn))
            );
        } else if (rec.status === "IN_PROGRESS") {
            actions.append(
                createActionBtn("Update progress", "secondary btn-sm", btn => openLifecycleModal("#modal-maint-progress", rec, btn)),
                createActionBtn("Complete repair", "primary btn-sm", btn => openLifecycleModal("#modal-maint-complete", rec, btn)),
                createActionBtn("Retire unit", "quiet btn-sm", btn => openLifecycleModal("#modal-maint-retire", rec, btn))
            );
        } else {
            actions.append(el("span", "Closed workflow (read-only)", "badge badge-readonly"));
        }

        card.append(head, issue);
        if (notes) card.append(notes);
        card.append(meta, actions);
        return card;
    }));
}

function renderPagination() {
    const pager = $("#maint-pagination");
    const p = state.page;
    pager.replaceChildren(
        el("span", `Page ${p.page + 1} of ${Math.max(1, p.totalPages)} (${p.totalElements} tickets)`, "kpi-sub")
    );
    const btns = el("div", null, "actions");
    const prev = el("button", "Previous", "secondary btn-sm");
    prev.type = "button";
    prev.disabled = p.page <= 0;
    prev.addEventListener("click", () => loadTickets(p.page - 1));

    const next = el("button", "Next", "secondary btn-sm");
    next.type = "button";
    next.disabled = p.page + 1 >= p.totalPages;
    next.addEventListener("click", () => loadTickets(p.page + 1));

    btns.append(prev, next);
    pager.append(btns);
}

async function loadTickets(pageNum = state.pageNum) {
    state.pageNum = Math.max(0, pageNum);
    const params = new URLSearchParams({page: String(state.pageNum), size: "12"});
    const q = $("#maint-search").value.trim();
    const status = $("#maint-status").value;
    const eqId = $("#maint-equipment").value;
    if (q) params.set("q", q);
    if (status) params.set("status", status);
    if (eqId) params.set("equipmentId", eqId);

    state.page = await api(`${MAINT_API}?${params.toString()}`);
    renderTickets();
    renderPagination();
}

async function refreshAll() {
    const [summary, inventories] = await Promise.all([
        api(`${MAINT_API}/summary`),
        api(INV_API)
    ]);
    state.summary = summary;
    state.inventories = inventories;
    renderKpis();
    renderEquipmentFilters();
    renderBreakdownTable();
    await loadTickets(state.pageNum);
}

async function refreshCreateAssetOptions(preferredAssetId = "") {
    const form = $("#form-create-maint");
    const eqId = form.elements.equipmentId.value;
    const sourceStatus = form.elements.sourceStatus.value;
    const assetSel = form.elements.assetId;
    const qtyInput = form.elements.quantity;
    const hint = $("#create-maint-stock-hint");

    if (!eqId) {
        assetSel.replaceChildren(new Option("Bulk / unserialized quantity", ""));
        hint.textContent = "";
        return;
    }

    const detail = await api(`${INV_API}/${eqId}`);
    state.createDetail = detail;
    const snap = detail.stock;

    assetSel.replaceChildren();
    if (snap.trackingMode !== "SERIALIZED") {
        assetSel.add(new Option("Bulk / unserialized quantity", ""));
    }
    const eligibleAssets = detail.assets.filter(a => a.status === sourceStatus);
    for (const a of eligibleAssets) {
        assetSel.add(new Option(`${a.assetCode} (${a.condition}${a.serialNumber ? " · " + a.serialNumber : ""})`, a.id));
    }

    if (preferredAssetId && eligibleAssets.some(a => String(a.id) === String(preferredAssetId))) {
        assetSel.value = String(preferredAssetId);
    } else if (snap.trackingMode === "SERIALIZED" && eligibleAssets.length) {
        assetSel.value = String(eligibleAssets[0].id);
    } else {
        assetSel.value = "";
    }

    const bucketQty = sourceStatus === "AVAILABLE" ? snap.availableQuantity : snap.damagedQuantity;
    const serializedCount = eligibleAssets.length;
    const bulkEligible = Math.max(0, bucketQty - serializedCount);
    hint.textContent = `${snap.trackingMode} mode · ${bucketQty} total in ${sourceStatus} (${serializedCount} serialized asset(s), ${bulkEligible} unserialized bulk unit(s)).`;

    const isAssetSelected = Boolean(assetSel.value);
    if (isAssetSelected) {
        qtyInput.value = "1";
        qtyInput.disabled = true;
    } else {
        qtyInput.disabled = false;
        qtyInput.value = "1";
    }
}

function openLifecycleModal(selector, record, opener) {
    state.activeRecord = record;
    const dialog = $(selector);
    const form = dialog.querySelector("form");
    form.reset();

    if (selector === "#modal-maint-start") {
        $("#maint-start-context").textContent = `Ticket #${record.id} (${record.equipmentName}) · v${record.version}`;
        if (record.maintenanceCost != null) form.elements.estimatedCost.value = String(record.maintenanceCost);
    } else if (selector === "#modal-maint-progress") {
        $("#maint-progress-context").textContent = `Ticket #${record.id} (${record.status}) · v${record.version}`;
        if (record.maintenanceCost != null) form.elements.maintenanceCost.value = String(record.maintenanceCost);
        if (record.resolutionNotes) form.elements.notes.value = record.resolutionNotes;
    } else if (selector === "#modal-maint-complete") {
        $("#maint-complete-context").textContent = `Restores ${record.quantity} unit(s) back to AVAILABLE · v${record.version}`;
        if (record.maintenanceCost != null) form.elements.maintenanceCost.value = String(record.maintenanceCost);
    } else if (selector === "#modal-maint-retire") {
        $("#maint-retire-context").textContent = `Permanently moves ${record.quantity} unit(s) to RETIRED · v${record.version}`;
        if (record.maintenanceCost != null) form.elements.maintenanceCost.value = String(record.maintenanceCost);
    } else if (selector === "#modal-maint-cancel") {
        $("#maint-cancel-context").textContent = `Cancels OPEN ticket #${record.id} and restores ${record.quantity} unit(s) to ${record.sourceStatus} · v${record.version}`;
    }

    openModal(dialog, opener);
}

async function submitModal(dialog, form, fn) {
    if (form.getAttribute("aria-busy") === "true") return;
    const submitBtn = form.querySelector('button[type="submit"]');
    const original = submitBtn.textContent;
    const controls = Array.from(form.elements).filter(c => !c.disabled);
    controls.forEach(c => { c.disabled = true; });
    form.setAttribute("aria-busy", "true");
    submitBtn.textContent = "Processing…";
    clearConflictBanner();
    setBannerNotice("");
    try {
        await fn();
        dialog.close();
        await refreshAll();
    } catch (error) {
        if (error.status === 409) {
            dialog.close();
            setBannerNotice("Concurrent maintenance conflict (409). Please review the refreshed server state.", true);
            showConflictBanner(error.message, refreshAll);
            refreshAll().catch(() => {});
        } else {
            toast(error.message, true);
            setBannerNotice(error.message, true);
        }
    } finally {
        controls.forEach(c => { c.disabled = false; });
        form.removeAttribute("aria-busy");
        submitBtn.textContent = original;
    }
}

function wireEvents() {
    $("#maint-search").addEventListener("input", () => loadTickets(0).catch(e => toast(e.message, true)));
    $("#maint-status").addEventListener("change", () => loadTickets(0).catch(e => toast(e.message, true)));
    $("#maint-equipment").addEventListener("change", () => loadTickets(0).catch(e => toast(e.message, true)));
    $("#refresh-maint-btn").addEventListener("click", () => refreshAll().catch(e => toast(e.message, true)));

    $("#export-maint-btn").addEventListener("click", async () => {
        try {
            const params = new URLSearchParams();
            const q = $("#maint-search").value.trim();
            const status = $("#maint-status").value;
            const eqId = $("#maint-equipment").value;
            if (q) params.set("q", q);
            if (status) params.set("status", status);
            if (eqId) params.set("equipmentId", eqId);
            const qs = params.toString() ? "?" + params.toString() : "";
            await downloadServerCsv(`${MAINT_API}/export${qs}`, "protopool-maintenance.csv");
            toast("Maintenance CSV downloaded.");
        } catch (error) {
            toast(error.message, true);
        }
    });

    $("#open-create-maint").addEventListener("click", async e => {
        const form = $("#form-create-maint");
        const prevEq = form.elements.equipmentId.value;
        form.reset();
        if (prevEq) form.elements.equipmentId.value = prevEq;
        await refreshCreateAssetOptions();
        openModal($("#modal-create-maint"), e.currentTarget);
    });

    $("#form-create-maint").elements.equipmentId.addEventListener("change", () =>
        refreshCreateAssetOptions().catch(e => toast(e.message, true)));
    $("#form-create-maint").elements.sourceStatus.addEventListener("change", () =>
        refreshCreateAssetOptions().catch(e => toast(e.message, true)));
    $("#form-create-maint").elements.assetId.addEventListener("change", e => {
        const qtyInput = $("#form-create-maint").elements.quantity;
        if (e.target.value) {
            qtyInput.value = "1";
            qtyInput.disabled = true;
        } else {
            qtyInput.disabled = false;
        }
    });

    for (const dlg of document.querySelectorAll("dialog.modal")) {
        bindModalControls(dlg);
        wireModalReturnFocus(dlg);
    }

    $("#form-create-maint").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const assetVal = form.elements.assetId.value;
        const estRaw = form.elements.estimatedCost.value.trim();
        const payload = {
            equipmentId: Number(form.elements.equipmentId.value),
            assetId: assetVal ? Number(assetVal) : null,
            quantity: assetVal ? 1 : Number(form.elements.quantity.value),
            sourceStatus: form.elements.sourceStatus.value,
            issueDescription: form.elements.issueDescription.value.trim(),
            condition: form.elements.condition.value,
            notes: form.elements.notes.value.trim() || null,
            estimatedCost: estRaw ? Number(estRaw) : null
        };
        submitModal($("#modal-create-maint"), form, async () => {
            const created = await api(MAINT_API, "POST", payload);
            toast(`Maintenance request #${created.id} created.`);
        });
    });

    $("#form-maint-start").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const rec = state.activeRecord;
        if (!rec) return;
        const costRaw = form.elements.estimatedCost.value.trim();
        submitModal($("#modal-maint-start"), form, async () => {
            await api(`${MAINT_API}/${rec.id}/start`, "POST", {
                estimatedCost: costRaw ? Number(costRaw) : null,
                notes: form.elements.notes.value.trim() || null,
                version: rec.version
            });
            toast(`Maintenance #${rec.id} moved to IN_PROGRESS.`);
        });
    });

    $("#form-maint-progress").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const rec = state.activeRecord;
        if (!rec) return;
        const costRaw = form.elements.maintenanceCost.value.trim();
        submitModal($("#modal-maint-progress"), form, async () => {
            await api(`${MAINT_API}/${rec.id}/progress`, "PATCH", {
                notes: form.elements.notes.value.trim() || null,
                maintenanceCost: costRaw ? Number(costRaw) : null,
                condition: form.elements.condition.value || null,
                version: rec.version
            });
            toast(`Progress updated for ticket #${rec.id}.`);
        });
    });

    $("#form-maint-complete").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const rec = state.activeRecord;
        if (!rec) return;
        const costRaw = form.elements.maintenanceCost.value.trim();
        submitModal($("#modal-maint-complete"), form, async () => {
            await api(`${MAINT_API}/${rec.id}/complete`, "POST", {
                maintenanceCost: costRaw ? Number(costRaw) : null,
                resolutionNotes: form.elements.resolutionNotes.value.trim() || null,
                condition: form.elements.condition.value || null,
                version: rec.version
            });
            toast(`Ticket #${rec.id} completed and stock returned to Available.`);
        });
    });

    $("#form-maint-retire").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const rec = state.activeRecord;
        if (!rec) return;
        if (!window.confirm(`Permanently retire ${rec.quantity} unit(s) from #${rec.id}?`)) return;
        const costRaw = form.elements.maintenanceCost.value.trim();
        submitModal($("#modal-maint-retire"), form, async () => {
            await api(`${MAINT_API}/${rec.id}/retire`, "POST", {
                maintenanceCost: costRaw ? Number(costRaw) : null,
                resolutionNotes: form.elements.resolutionNotes.value.trim() || null,
                version: rec.version
            });
            toast(`Ticket #${rec.id} retired.`);
        });
    });

    $("#form-maint-cancel").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const rec = state.activeRecord;
        if (!rec) return;
        if (!window.confirm(`Cancel OPEN ticket #${rec.id} and restore stock to ${rec.sourceStatus}?`)) return;
        submitModal($("#modal-maint-cancel"), form, async () => {
            await api(`${MAINT_API}/${rec.id}/cancel`, "POST", {
                reason: form.elements.reason.value.trim() || null,
                version: rec.version
            });
            toast(`Ticket #${rec.id} cancelled and ${rec.sourceStatus} stock restored.`);
        });
    });
}

initVerifiedOwnerWorkspace("maintenance", async () => {
    wireEvents();
    await refreshAll();

    const params = new URLSearchParams(location.search);
    const newFor = params.get("newFor");
    const preAsset = params.get("assetId") || "";
    if (newFor && state.inventories.some(i => String(i.equipmentId) === newFor)) {
        const form = $("#form-create-maint");
        form.reset();
        form.elements.equipmentId.value = newFor;
        await refreshCreateAssetOptions(preAsset);
        openModal($("#modal-create-maint"));
    }
});
