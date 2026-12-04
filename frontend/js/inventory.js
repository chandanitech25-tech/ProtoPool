import {api} from "./api.js";
import {downloadServerCsv} from "./csv-export.js";
import {
    $, bindModalControls, clearConflictBanner, el, formatDateTime, initVerifiedOwnerWorkspace,
    inr, openModal, setBannerNotice, setSidebarActive, showConflictBanner, statusBadge, toast,
    wireModalReturnFocus
} from "./owner-shell.js";

const INV_API = "/api/v1/owner/inventory";
const MAINT_API = "/api/v1/owner/maintenance";

const state = {
    summary: null,
    maintSummary: null,
    inventories: [],
    lowStock: [],
    movementsPage: {items: [], page: 0, size: 15, totalPages: 0, totalElements: 0},
    selectedEquipmentId: null,
    selectedDetail: null,
    selectedAssets: [],
    editingAsset: null,
    movementEquipmentId: "",
    movementPageNum: 0,
    activeSnapshot: null
};

const PANES = new Set(["overview", "stock", "assets", "movements", "reports"]);

function currentPane() {
    const hash = location.hash.replace(/^#/, "").toLowerCase();
    return PANES.has(hash) ? hash : "overview";
}

function showActivePane() {
    const pane = currentPane();
    for (const sec of document.querySelectorAll("[data-pane]")) {
        sec.hidden = sec.dataset.pane !== pane;
    }
    setSidebarActive(pane);
    const titles = {
        overview: "Inventory Overview",
        stock: "Equipment Stock Management",
        assets: "Individual Serialized Assets",
        movements: "Inventory Movement Timeline",
        reports: "Low-Stock Alerts & Reports"
    };
    $("#workspace-heading").textContent = titles[pane] || "Inventory Management";
}

function renderKpis() {
    const s = state.summary;
    const m = state.maintSummary;
    const grid = $("#kpi-grid");
    if (!s || !grid) return;

    const cards = [
        {label: "Total active units", value: s.totalActiveUnits, sub: `${s.totalListings} listings · excludes retired`, cls: "kpi-card"},
        {label: "Available stock", value: s.availableUnits, sub: "Ready for allocation", cls: "kpi-card accent"},
        {label: "Reserved stock", value: s.reservedUnits, sub: "Booking module in Phase 5", badge: "Read-only", cls: "kpi-card muted-card"},
        {label: "Issued stock", value: s.issuedUnits, sub: "Active checkouts (Phase 5)", badge: "Read-only", cls: "kpi-card muted-card"},
        {label: "Damaged units", value: s.damagedUnits, sub: "Awaiting triage or repair", cls: s.damagedUnits > 0 ? "kpi-card warn" : "kpi-card"},
        {label: "Under maintenance", value: s.maintenanceUnits, sub: "Isolated from rentals", cls: "kpi-card"},
        {label: "Retired equipment", value: s.retiredUnits, sub: "Non-active end-of-life", cls: "kpi-card muted-card"},
        {label: "Low-stock listings", value: s.lowStockListingsCount, sub: "At or below threshold", cls: s.lowStockListingsCount > 0 ? "kpi-card warn" : "kpi-card"},
        {label: "Maintenance spend", value: inr.format(m?.totalMaintenanceCost ?? 0), sub: `${m?.openCount ?? 0} open · ${m?.inProgressCount ?? 0} in progress`, cls: "kpi-card accent"}
    ];

    grid.replaceChildren(...cards.map(card => {
        const box = el("article", null, card.cls);
        const top = el("div", null, "kpi-label");
        top.append(el("span", card.label));
        if (card.badge) top.append(el("span", card.badge, "badge badge-readonly"));
        box.append(top, el("div", String(card.value), "kpi-value"), el("div", card.sub, "kpi-sub"));
        return box;
    }));
}

function renderCategoryChart() {
    const host = $("#category-chart");
    const breakdown = state.summary?.categoryBreakdown || {};
    const entries = Object.entries(breakdown);
    if (!entries.length) {
        host.replaceChildren(el("div", "No equipment listings yet. Publish equipment to see category distribution.", "empty-state"));
        return;
    }

    host.replaceChildren(...entries.map(([name, c]) => {
        const total = Math.max(1, c.totalActiveUnits);
        const availPct = Math.round((c.availableUnits / total) * 100);
        const maintPct = Math.round((c.maintenanceUnits / total) * 100);
        const dmgPct = Math.round((c.damagedUnits / total) * 100);
        const otherPct = Math.max(0, 100 - availPct - maintPct - dmgPct);

        const row = el("div", null, "chart-row");
        const head = el("div", null, "chart-head");
        head.append(
            el("strong", name),
            el("span", `${c.totalActiveUnits} active (${c.availableUnits} avail · ${c.maintenanceUnits} maint · ${c.damagedUnits} damaged)`, "kpi-sub")
        );
        const bar = el("div", null, "chart-bar");
        bar.setAttribute("role", "img");
        bar.setAttribute("aria-label", `${name}: ${c.availableUnits} available, ${c.maintenanceUnits} maintenance, ${c.damagedUnits} damaged`);

        const addSeg = (pct, cls) => {
            if (pct <= 0) return;
            const seg = el("div", null, cls);
            seg.style.width = pct + "%";
            bar.append(seg);
        };
        addSeg(availPct, "chart-seg-avail");
        addSeg(maintPct, "chart-seg-maint");
        addSeg(dmgPct, "chart-seg-dmg");
        addSeg(otherPct, "chart-seg-other");

        row.append(head, bar);
        return row;
    }));
}

function renderLowStockLists() {
    const overviewHost = $("#overview-low-stock");
    const reportHost = $("#reports-low-stock");

    if (!state.lowStock.length) {
        const empty = el("p", "All equipment listings are currently above their low-stock thresholds.", "empty-state");
        overviewHost.replaceChildren(empty.cloneNode(true));
        reportHost.replaceChildren(empty);
        return;
    }

    overviewHost.replaceChildren(...state.lowStock.slice(0, 4).map(item => {
        const row = el("div", null, "fact");
        const left = el("div");
        left.append(el("strong", item.equipmentName), el("div", `${item.availableQuantity} left (threshold ${item.lowStockThreshold})`, "kpi-sub"));
        const btn = el("button", "Replenish", "secondary btn-sm");
        btn.type = "button";
        btn.addEventListener("click", () => openAddStockModal(item, btn));
        row.append(left, btn);
        return row;
    }));

    const table = el("table", null, "data-table");
    table.innerHTML = `<thead><tr>
        <th>Equipment</th><th>Category</th><th>Available</th><th>Threshold</th><th>Tracking</th><th>Action</th>
    </tr></thead><tbody></tbody>`;
    const tbody = table.querySelector("tbody");
    for (const item of state.lowStock) {
        const tr = document.createElement("tr");
        const nameCell = el("td");
        nameCell.append(el("strong", item.equipmentName));
        const actionCell = el("td");
        const actions = el("div", null, "actions");
        if (item.trackingMode === "SERIALIZED") {
            const reg = el("button", "Register asset", "primary btn-sm");
            reg.type = "button";
            reg.addEventListener("click", () => {
                location.hash = "assets";
                selectAssetEquipment(item.equipmentId);
            });
            actions.append(reg);
        } else {
            const addBtn = el("button", "Add stock", "primary btn-sm");
            addBtn.type = "button";
            addBtn.addEventListener("click", () => openAddStockModal(item, addBtn));
            actions.append(addBtn);
        }
        const threshBtn = el("button", "Threshold", "secondary btn-sm");
        threshBtn.type = "button";
        threshBtn.addEventListener("click", () => openThresholdModal(item, threshBtn));
        actions.append(threshBtn);
        actionCell.append(actions);

        tr.append(
            nameCell,
            el("td", item.categoryName),
            el("td", String(item.availableQuantity), "num"),
            el("td", String(item.lowStockThreshold), "num"),
            (() => { const td = el("td"); td.append(statusBadge(item.trackingMode)); return td; })(),
            actionCell
        );
        tbody.append(tr);
    }
    reportHost.replaceChildren(table);
}

function renderStockTable() {
    const wrap = $("#stock-table-wrap");
    if (!state.inventories.length) {
        wrap.replaceChildren(el("div", "No matching equipment inventory records found.", "empty-state"));
        return;
    }

    const table = el("table", null, "data-table");
    table.innerHTML = `<thead><tr>
        <th>Equipment</th><th>Mode</th><th>Available</th><th>Reserved / Issued</th>
        <th>Damaged</th><th>Maint.</th><th>Retired</th><th>Actions</th>
    </tr></thead><tbody></tbody>`;
    const tbody = table.querySelector("tbody");

    for (const item of state.inventories) {
        const tr = document.createElement("tr");

        const nameTd = el("td");
        nameTd.append(el("strong", item.equipmentName), el("div", item.categoryName, "kpi-sub"));
        if (item.lowStock) {
            nameTd.append(el("span", `Low stock (<= ${item.lowStockThreshold})`, "badge badge-low"));
        }

        const modeTd = el("td");
        modeTd.append(statusBadge(item.trackingMode));

        const resIssTd = el("td");
        resIssTd.append(
            el("span", `${item.reservedQuantity} / ${item.issuedQuantity}`, "num"),
            el("div", "Read-only", "kpi-sub")
        );

        const actionsTd = el("td");
        const actions = el("div", null, "actions");

        const addBtn = el("button", "Add stock", "primary btn-sm");
        addBtn.type = "button";
        if (item.trackingMode === "SERIALIZED") {
            addBtn.disabled = true;
            addBtn.title = "SERIALIZED mode requires registering individual assets";
        }
        addBtn.addEventListener("click", () => openAddStockModal(item, addBtn));

        const adjBtn = el("button", "Adjust", "secondary btn-sm");
        adjBtn.type = "button";
        adjBtn.addEventListener("click", () => openAdjustModal(item, adjBtn));

        const maintLink = el("a", "Maintenance", "quiet btn-sm button-link");
        maintLink.href = "/maintenance.html?newFor=" + item.equipmentId;

        const assetBtn = el("button", "Assets", "quiet btn-sm");
        assetBtn.type = "button";
        assetBtn.addEventListener("click", async () => {
            await selectAssetEquipment(item.equipmentId);
            location.hash = "assets";
        });

        const threshBtn = el("button", "Threshold", "quiet btn-sm");
        threshBtn.type = "button";
        threshBtn.addEventListener("click", () => openThresholdModal(item, threshBtn));

        actions.append(addBtn, adjBtn, maintLink, assetBtn, threshBtn);
        actionsTd.append(actions);

        tr.append(
            nameTd,
            modeTd,
            el("td", String(item.availableQuantity), "num"),
            resIssTd,
            el("td", String(item.damagedQuantity), "num"),
            el("td", String(item.maintenanceQuantity), "num"),
            el("td", String(item.retiredQuantity), "num"),
            actionsTd
        );
        tbody.append(tr);
    }

    wrap.replaceChildren(table);
}

function renderEquipmentSelectors() {
    const assetSel = $("#asset-equipment");
    const moveSel = $("#movement-equipment");
    const prevAssetVal = assetSel.value || (state.selectedEquipmentId ? String(state.selectedEquipmentId) : "");
    const prevMoveVal = moveSel.value || state.movementEquipmentId;

    assetSel.replaceChildren();
    moveSel.replaceChildren(new Option("All my equipment", ""));

    for (const item of state.inventories) {
        assetSel.add(new Option(`${item.equipmentName} (${item.trackingMode})`, item.equipmentId));
        moveSel.add(new Option(item.equipmentName, item.equipmentId));
    }

    if (prevAssetVal && state.inventories.some(i => String(i.equipmentId) === String(prevAssetVal))) {
        assetSel.value = String(prevAssetVal);
    } else if (state.inventories.length) {
        assetSel.value = String(state.inventories[0].equipmentId);
    }
    state.selectedEquipmentId = assetSel.value ? Number(assetSel.value) : null;

    if (prevMoveVal) {
        moveSel.value = prevMoveVal;
    }
    $("#open-register-asset").disabled = !state.selectedEquipmentId;
}

function renderAssetsTable() {
    const wrap = $("#assets-table-wrap");
    const modeNote = $("#asset-mode-note");
    if (!state.selectedEquipmentId || !state.selectedDetail) {
        modeNote.textContent = "Select an equipment listing to inspect or register serialized assets.";
        wrap.replaceChildren(el("div", "No equipment listing available for asset management.", "empty-state"));
        return;
    }

    const snap = state.selectedDetail.stock;
    modeNote.textContent = `${snap.equipmentName} · Tracking mode: ${snap.trackingMode} · ${snap.availableQuantity} available · ${state.selectedDetail.assets.length} total tracked asset(s).`;

    if (!state.selectedAssets.length) {
        wrap.replaceChildren(el("div", "No serialized assets match the current filter.", "empty-state"));
        return;
    }

    const table = el("table", null, "data-table");
    table.innerHTML = `<thead><tr>
        <th>Asset Code</th><th>Serial Number</th><th>Status</th><th>Condition</th><th>Notes</th><th>Updated</th><th>Action</th>
    </tr></thead><tbody></tbody>`;
    const tbody = table.querySelector("tbody");

    for (const asset of state.selectedAssets) {
        const tr = document.createElement("tr");
        const statusTd = el("td");
        statusTd.append(statusBadge(asset.status));
        const actTd = el("td");
        const inspectBtn = el("button", "Inspect / Edit", "secondary btn-sm");
        inspectBtn.type = "button";
        inspectBtn.addEventListener("click", () => openEditAssetModal(asset, inspectBtn));
        actTd.append(inspectBtn);

        tr.append(
            el("td", asset.assetCode, "num"),
            el("td", asset.serialNumber || "—"),
            statusTd,
            el("td", asset.condition),
            el("td", asset.notes || "—"),
            el("td", formatDateTime(asset.updatedAt)),
            actTd
        );
        tbody.append(tr);
    }
    wrap.replaceChildren(table);
}

function renderMovements(targetHost, items) {
    if (!items.length) {
        targetHost.replaceChildren(el("div", "No inventory movements recorded yet.", "empty-state"));
        return;
    }
    targetHost.replaceChildren(...items.map(m => {
        const card = el("article", null, "timeline-item");
        const top = el("div", null, "timeline-top");
        const titleWrap = el("div");
        titleWrap.append(el("strong", m.equipmentName));
        if (m.assetCode) {
            titleWrap.append(el("span", " · " + m.assetCode, "num"));
        }
        const badges = el("div", null, "actions");
        badges.append(statusBadge(m.movementType));
        const deltaSign = m.quantityDelta > 0 && m.newStatus === "AVAILABLE" ? "+" + m.quantityDelta : String(m.quantityDelta);
        badges.append(el("span", `Delta ${deltaSign} · Avail after: ${m.availableAfter}`, "badge badge-slate"));
        top.append(titleWrap, badges);

        const transition = m.previousStatus ? `${m.previousStatus} -> ${m.newStatus}` : m.newStatus;
        card.append(
            top,
            el("p", `${transition} · ${m.reason}`),
            el("div", `By ${m.performedByName} · ${formatDateTime(m.createdAt)}`, "kpi-sub")
        );
        return card;
    }));
}

function renderMovementPagination() {
    const pager = $("#movements-pagination");
    const pageData = state.movementsPage;
    pager.replaceChildren();
    pager.append(el("span", `Page ${pageData.page + 1} of ${Math.max(1, pageData.totalPages)} (${pageData.totalElements} movements)`, "kpi-sub"));

    const btns = el("div", null, "actions");
    const prev = el("button", "Previous", "secondary btn-sm");
    prev.type = "button";
    prev.disabled = pageData.page <= 0;
    prev.addEventListener("click", () => loadMovements(pageData.page - 1));

    const next = el("button", "Next", "secondary btn-sm");
    next.type = "button";
    next.disabled = pageData.page + 1 >= pageData.totalPages;
    next.addEventListener("click", () => loadMovements(pageData.page + 1));

    btns.append(prev, next);
    pager.append(btns);
}

async function loadMovements(pageNum = state.movementPageNum) {
    state.movementPageNum = Math.max(0, pageNum);
    const eqId = state.movementEquipmentId;
    const baseUrl = eqId ? `${INV_API}/${eqId}/movements` : `${INV_API}/movements`;
    const data = await api(`${baseUrl}?page=${state.movementPageNum}&size=15`);
    state.movementsPage = data;
    renderMovements($("#movements-timeline"), data.items);
    renderMovementPagination();
}

async function selectAssetEquipment(equipmentId) {
    if (!equipmentId) {
        state.selectedDetail = null;
        state.selectedAssets = [];
        renderAssetsTable();
        return;
    }
    state.selectedEquipmentId = Number(equipmentId);
    $("#asset-equipment").value = String(equipmentId);
    const statusFilter = $("#asset-status").value;
    const q = $("#asset-search").value.trim();
    const params = new URLSearchParams();
    if (statusFilter) params.set("status", statusFilter);
    if (q) params.set("q", q);
    const qs = params.toString() ? "?" + params.toString() : "";

    const [detail, filteredAssets] = await Promise.all([
        api(`${INV_API}/${equipmentId}`),
        api(`${INV_API}/${equipmentId}/assets${qs}`)
    ]);
    state.selectedDetail = detail;
    state.selectedAssets = filteredAssets;
    renderAssetsTable();
}

async function loadStockList() {
    const q = $("#stock-search").value.trim();
    const lowOnly = $("#stock-low-only").checked;
    const params = new URLSearchParams();
    if (q) params.set("q", q);
    if (lowOnly) params.set("lowStockOnly", "true");
    const qs = params.toString() ? "?" + params.toString() : "";
    state.inventories = await api(INV_API + qs);
    renderStockTable();
}

async function refreshAll() {
    const [summary, maintSummary, inventories, lowStock, recentMoves] = await Promise.all([
        api(`${INV_API}/summary`),
        api(`${MAINT_API}/summary`),
        api(INV_API),
        api(`${INV_API}/low-stock`),
        api(`${INV_API}/movements?page=0&size=5`)
    ]);
    state.summary = summary;
    state.maintSummary = maintSummary;
    state.lowStock = lowStock;

    const searchQ = $("#stock-search").value.trim();
    const lowOnly = $("#stock-low-only").checked;
    if (searchQ || lowOnly) {
        await loadStockList();
    } else {
        state.inventories = inventories;
        renderStockTable();
    }

    renderKpis();
    renderCategoryChart();
    renderLowStockLists();
    renderMovements($("#overview-movements"), recentMoves.items);

    const prevSel = state.selectedEquipmentId;
    const urlEqId = new URLSearchParams(location.search).get("equipmentId");
    const preferredEqId = urlEqId && inventories.some(i => String(i.equipmentId) === urlEqId)
        ? Number(urlEqId) : prevSel;

    renderEquipmentSelectors();
    if (preferredEqId) {
        await selectAssetEquipment(preferredEqId);
    } else if (state.selectedEquipmentId) {
        await selectAssetEquipment(state.selectedEquipmentId);
    } else {
        renderAssetsTable();
    }
    await loadMovements(state.movementPageNum);
}

function handleMutationError(dialog, error) {
    if (error.status === 409) {
        dialog?.close();
        setBannerNotice("Concurrent update detected (409). Please review the refreshed server state.", true);
        showConflictBanner(error.message, refreshAll);
        refreshAll().catch(() => {});
        return;
    }
    toast(error.message, true);
    setBannerNotice(error.message, true);
}

async function runModalSubmit(dialog, form, task) {
    if (form.getAttribute("aria-busy") === "true") return;
    const submitBtn = form.querySelector('button[type="submit"]');
    const originalLabel = submitBtn.textContent;
    const controls = Array.from(form.elements).filter(c => !c.disabled);
    controls.forEach(c => { c.disabled = true; });
    form.setAttribute("aria-busy", "true");
    submitBtn.textContent = "Saving…";
    clearConflictBanner();
    setBannerNotice("");
    try {
        await task();
        dialog.close();
        await refreshAll();
    } catch (error) {
        handleMutationError(dialog, error);
    } finally {
        controls.forEach(c => { c.disabled = false; });
        form.removeAttribute("aria-busy");
        submitBtn.textContent = originalLabel;
    }
}

function openAddStockModal(snapshot, opener) {
    state.activeSnapshot = snapshot;
    const form = $("#form-add-stock");
    form.reset();
    form.elements.quantity.value = "1";
    $("#add-stock-context").textContent = `${snapshot.equipmentName} · Current available: ${snapshot.availableQuantity} (v${snapshot.version})`;
    openModal($("#modal-add-stock"), opener);
}

async function openAdjustModal(snapshot, opener) {
    state.activeSnapshot = snapshot;
    const form = $("#form-adjust-stock");
    form.reset();
    form.elements.quantity.value = "1";
    $("#adjust-stock-context").textContent = `${snapshot.equipmentName} (${snapshot.trackingMode}) · Avail ${snapshot.availableQuantity}, Damaged ${snapshot.damagedQuantity}, Maint ${snapshot.maintenanceQuantity}`;

    const assetSel = form.elements.assetId;
    assetSel.replaceChildren(new Option("Bulk / unserialized stock", ""));
    try {
        const detail = await api(`${INV_API}/${snapshot.equipmentId}`);
        for (const a of detail.assets) {
            if (a.status === "AVAILABLE" || a.status === "DAMAGED" || a.status === "MAINTENANCE") {
                assetSel.add(new Option(`${a.assetCode} (${a.status})`, a.id));
            }
        }
    } catch (error) {
        toast(error.message, true);
    }

    form.elements.quantity.disabled = snapshot.trackingMode === "SERIALIZED";
    if (snapshot.trackingMode === "SERIALIZED") {
        form.elements.quantity.value = "";
    }
    openModal($("#modal-adjust-stock"), opener);
}

function openThresholdModal(snapshot, opener) {
    state.activeSnapshot = snapshot;
    const form = $("#form-threshold");
    form.reset();
    form.elements.lowStockThreshold.value = String(snapshot.lowStockThreshold);
    $("#threshold-context").textContent = `${snapshot.equipmentName} · Available: ${snapshot.availableQuantity}`;
    openModal($("#modal-threshold"), opener);
}

function openEditAssetModal(asset, opener) {
    state.editingAsset = asset;
    const form = $("#form-edit-asset");
    form.reset();
    const meta = $("#asset-detail-meta");
    meta.replaceChildren();
    for (const [label, val] of [
        ["Asset Code", asset.assetCode],
        ["Status", asset.status],
        ["Version", "v" + asset.version],
        ["Registered", formatDateTime(asset.createdAt)]
    ]) {
        const row = el("div", null, "fact");
        row.append(el("dt", label), el("dd", val));
        meta.append(row);
    }
    form.elements.serialNumber.value = asset.serialNumber || "";
    form.elements.condition.value = asset.condition || "GOOD";
    form.elements.notes.value = asset.notes || "";
    $("#asset-maintenance-shortcut").href = `/maintenance.html?newFor=${asset.equipmentId}&assetId=${asset.id}`;
    openModal($("#modal-edit-asset"), opener);
}

async function exportInventoryCsv() {
    try {
        const params = new URLSearchParams();
        const q = $("#stock-search").value.trim();
        if (q) params.set("q", q);
        if ($("#stock-low-only").checked) params.set("lowStockOnly", "true");
        const qs = params.toString() ? "?" + params.toString() : "";
        await downloadServerCsv(`${INV_API}/export${qs}`, "protopool-inventory.csv");
        toast("Server inventory CSV downloaded.");
    } catch (error) {
        toast(error.message, true);
    }
}

async function exportLowStockCsv() {
    try {
        await downloadServerCsv(`${INV_API}/low-stock/export`, "protopool-low-stock.csv");
        toast("Low-stock CSV downloaded.");
    } catch (error) {
        toast(error.message, true);
    }
}

async function exportAssetsCsv() {
    try {
        const params = new URLSearchParams();
        if (state.selectedEquipmentId) params.set("equipmentId", String(state.selectedEquipmentId));
        const status = $("#asset-status").value;
        const q = $("#asset-search").value.trim();
        if (status) params.set("status", status);
        if (q) params.set("q", q);
        const qs = params.toString() ? "?" + params.toString() : "";
        await downloadServerCsv(`${INV_API}/assets/export${qs}`, "protopool-assets.csv");
        toast("Serialized assets CSV downloaded.");
    } catch (error) {
        toast(error.message, true);
    }
}

async function exportMovementsCsv() {
    try {
        const eqId = state.movementEquipmentId;
        const qs = eqId ? `?equipmentId=${encodeURIComponent(eqId)}` : "";
        await downloadServerCsv(`${INV_API}/movements/export${qs}`, "protopool-movements.csv");
        toast("Full movement ledger CSV downloaded.");
    } catch (error) {
        toast(error.message, true);
    }
}

function wireEvents() {
    window.addEventListener("hashchange", showActivePane);

    $("#stock-search").addEventListener("input", () => loadStockList().catch(e => toast(e.message, true)));
    $("#stock-low-only").addEventListener("change", () => loadStockList().catch(e => toast(e.message, true)));
    $("#refresh-stock-btn").addEventListener("click", () => refreshAll().catch(e => toast(e.message, true)));

    $("#asset-equipment").addEventListener("change", e => selectAssetEquipment(e.target.value).catch(err => toast(err.message, true)));
    $("#asset-status").addEventListener("change", () => selectAssetEquipment(state.selectedEquipmentId).catch(err => toast(err.message, true)));
    $("#asset-search").addEventListener("input", () => selectAssetEquipment(state.selectedEquipmentId).catch(err => toast(err.message, true)));

    $("#open-register-asset").addEventListener("click", e => {
        if (!state.selectedDetail) return;
        const form = $("#form-register-asset");
        form.reset();
        const snap = state.selectedDetail.stock;
        $("#register-asset-context").textContent = `${snap.equipmentName} (${snap.trackingMode}) · Available stock: ${snap.availableQuantity}`;
        openModal($("#modal-register-asset"), e.currentTarget);
    });

    $("#movement-equipment").addEventListener("change", e => {
        state.movementEquipmentId = e.target.value;
        loadMovements(0).catch(err => toast(err.message, true));
    });
    $("#refresh-movements-btn").addEventListener("click", () => loadMovements(state.movementPageNum).catch(err => toast(err.message, true)));

    $("#export-inventory-btn").addEventListener("click", exportInventoryCsv);
    $("#export-reports-btn").addEventListener("click", exportLowStockCsv);
    $("#report-csv-inventory").addEventListener("click", exportInventoryCsv);
    $("#report-csv-low-stock").addEventListener("click", exportLowStockCsv);
    $("#export-assets-btn").addEventListener("click", exportAssetsCsv);
    $("#report-csv-assets").addEventListener("click", exportAssetsCsv);
    $("#export-movements-btn").addEventListener("click", exportMovementsCsv);
    $("#report-csv-movements").addEventListener("click", exportMovementsCsv);

    for (const dlg of document.querySelectorAll("dialog.modal")) {
        bindModalControls(dlg);
        wireModalReturnFocus(dlg);
    }

    $("#form-add-stock").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const snap = state.activeSnapshot;
        if (!snap) return;
        runModalSubmit($("#modal-add-stock"), form, async () => {
            await api(`${INV_API}/${snap.equipmentId}/stock`, "POST", {
                quantity: Number(form.elements.quantity.value),
                reason: form.elements.reason.value.trim(),
                version: snap.version
            });
            toast("Stock updated.");
        });
    });

    $("#form-adjust-stock").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const snap = state.activeSnapshot;
        if (!snap) return;
        const assetVal = form.elements.assetId.value;
        const fromStatus = form.elements.fromStatus.value;
        const toStatus = form.elements.toStatus.value;
        if (fromStatus === toStatus) {
            toast("Source and target status must differ.", true);
            return;
        }
        if (toStatus === "RETIRED" && !window.confirm("Retiring equipment is permanent and removes it from active fleet. Continue?")) {
            return;
        }
        runModalSubmit($("#modal-adjust-stock"), form, async () => {
            await api(`${INV_API}/${snap.equipmentId}/adjust`, "POST", {
                fromStatus,
                toStatus,
                assetId: assetVal ? Number(assetVal) : null,
                quantity: assetVal ? null : Number(form.elements.quantity.value),
                reason: form.elements.reason.value.trim(),
                version: snap.version
            });
            toast("Stock status adjusted.");
        });
    });

    $("#form-threshold").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const snap = state.activeSnapshot;
        if (!snap) return;
        runModalSubmit($("#modal-threshold"), form, async () => {
            await api(`${INV_API}/${snap.equipmentId}/threshold`, "PATCH", {
                lowStockThreshold: Number(form.elements.lowStockThreshold.value),
                version: snap.version
            });
            toast("Low-stock threshold saved.");
        });
    });

    $("#form-register-asset").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const eqId = state.selectedEquipmentId;
        if (!eqId) return;
        const fromExisting = form.elements.allocateMode.value === "existing";
        runModalSubmit($("#modal-register-asset"), form, async () => {
            const created = await api(`${INV_API}/${eqId}/assets`, "POST", {
                assetCode: form.elements.assetCode.value.trim() || null,
                serialNumber: form.elements.serialNumber.value.trim() || null,
                condition: form.elements.condition.value,
                notes: form.elements.notes.value.trim() || null,
                allocateFromExistingStock: fromExisting,
                initialStatus: form.elements.initialStatus.value,
                reason: form.elements.reason.value.trim() || null
            });
            toast(`Asset ${created.assetCode} registered.`);
        });
    });

    $("#form-edit-asset").addEventListener("submit", e => {
        e.preventDefault();
        const form = e.currentTarget;
        const asset = state.editingAsset;
        if (!asset) return;
        runModalSubmit($("#modal-edit-asset"), form, async () => {
            await api(`${INV_API}/${asset.equipmentId}/assets/${asset.id}`, "PUT", {
                serialNumber: form.elements.serialNumber.value.trim() || null,
                condition: form.elements.condition.value,
                notes: form.elements.notes.value.trim() || null,
                version: asset.version
            });
            toast(`Asset ${asset.assetCode} updated.`);
        });
    });
}

initVerifiedOwnerWorkspace(currentPane(), async () => {
    wireEvents();
    await refreshAll();
    showActivePane();
});
