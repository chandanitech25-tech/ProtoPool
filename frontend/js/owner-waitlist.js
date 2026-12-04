import {api} from "./api.js";
import {
    formatDateTime,
    link,
    make,
    renderEquipmentImage,
    statusPill
} from "./booking-shared.js";
import {
    $,
    el,
    initVerifiedOwnerWorkspace,
    toast
} from "./owner-shell.js";

const OWNER_WAITLIST_API = "/api/v1/owner/waitlist";
const OWNER_EQUIPMENT_API = "/api/v1/owner/equipment";

const state = {
    page: 0,
    size: 12,
    status: "",
    equipmentId: "",
    startDateFrom: "",
    endDateTo: "",
    seqSummary: 0,
    seqList: 0,
    ctrlSummary: null,
    ctrlList: null
};

async function loadEquipmentOptions() {
    const select = $("#owl-equipment");
    try {
        const items = await api(OWNER_EQUIPMENT_API);
        select.replaceChildren(el("option", "All equipment", ""));
        select.firstElementChild.value = "";
        for (const item of items || []) {
            const opt = el("option", item.name, "");
            opt.value = String(item.id);
            select.append(opt);
        }
    } catch {
        // Non-blocking filter enhancement
    }
}

async function loadSummary() {
    if (state.ctrlSummary) state.ctrlSummary.abort();
    state.ctrlSummary = new AbortController();
    const rev = ++state.seqSummary;

    try {
        const summary = await api(`${OWNER_WAITLIST_API}/summary`, "GET", undefined, {
            signal: state.ctrlSummary.signal
        });
        if (rev !== state.seqSummary) return;

        $("#wl-kpi-waiting").textContent = String(summary.waitingCount ?? 0);
        $("#wl-kpi-notified").textContent = String(summary.notifiedCount ?? 0);
        $("#wl-kpi-converted").textContent = String(summary.convertedCount ?? 0);
        $("#wl-kpi-cancelled").textContent = String(summary.cancelledCount ?? 0);
        $("#wl-kpi-expired").textContent = String(summary.expiredCount ?? 0);

        const body = $("#wl-breakdown-body");
        const rows = Array.isArray(summary.byEquipment) ? summary.byEquipment : [];
        if (!rows.length) {
            const tr = el("tr");
            const td = el("td", "No equipment waitlist demand recorded yet.");
            td.colSpan = 5;
            tr.append(td);
            body.replaceChildren(tr);
            return;
        }

        body.replaceChildren(...rows.map(row => {
            const tr = el("tr");
            const tdName = el("td");
            tdName.append(link(row.equipmentName, `/equipment.html?id=${encodeURIComponent(row.equipmentId)}`));
            const tdWait = el("td", String(row.waitingCount ?? 0), "num");
            const tdNotif = el("td", String(row.notifiedCount ?? 0), "num");
            const tdConv = el("td", String(row.convertedCount ?? 0), "num");
            const tdAct = el("td");
            const filterBtn = make("button", "Filter queue", "secondary btn-sm");
            filterBtn.type = "button";
            filterBtn.addEventListener("click", () => {
                state.equipmentId = String(row.equipmentId);
                $("#owl-equipment").value = state.equipmentId;
                state.page = 0;
                loadWaitlist();
            });
            tdAct.append(filterBtn);
            tr.append(tdName, tdWait, tdNotif, tdConv, tdAct);
            return tr;
        }));
    } catch (error) {
        if (error.name === "AbortError") return;
        toast(error.message, true);
    }
}

function renderWaitlistCard(entry) {
    const card = make("article", null, "booking-item-card");
    const thumb = make("div", null, "booking-thumb");
    renderEquipmentImage(thumb, entry.equipmentId, entry.equipmentName, entry.imageKey);

    const meta = make("div", null, "booking-meta");
    const top = make("div", null, "booking-top");
    if (entry.queuePosition != null) {
        top.append(make("span", `FIFO #${entry.queuePosition}`, "booking-ref"));
    } else {
        top.append(make("span", `Entry #${entry.id}`, "booking-ref"));
    }
    top.append(statusPill(entry.status));

    const title = make("h3");
    title.append(link(entry.equipmentName, `/equipment.html?id=${encodeURIComponent(entry.equipmentId)}`));

    const studentLine = make(
        "p",
        `Student: ${entry.studentName}` + (entry.studentInstitution ? ` · ${entry.studentInstitution}` : ""),
        "metadata"
    );
    const windowLine = make(
        "p",
        `Requested window: ${entry.startDate} → ${entry.endDate} · ${entry.rentalDays} days · Qty ${entry.requestedQuantity}`,
        "metadata"
    );
    const tsParts = [`Joined ${formatDateTime(entry.joinedAt)}`];
    if (entry.notifiedAt) tsParts.push(`Notified ${formatDateTime(entry.notifiedAt)}`);
    if (entry.expiresAt) tsParts.push(`Deadline ${formatDateTime(entry.expiresAt)}`);
    tsParts.push(`Updated ${formatDateTime(entry.updatedAt)}`);

    meta.append(top, title, studentLine, windowLine, make("p", tsParts.join(" · "), "metadata"));

    const actions = make("div", null, "booking-card-actions");
    actions.append(link("View Listing", `/equipment.html?id=${encodeURIComponent(entry.equipmentId)}`, "secondary btn-sm"));
    actions.append(make("span", "Read-only FIFO", "badge badge-slate"));

    card.append(thumb, meta, actions);
    return card;
}

async function loadWaitlist() {
    const errEl = $("#owl-filter-error");
    errEl.hidden = true;
    if (state.startDateFrom && state.endDateTo && state.startDateFrom > state.endDateTo) {
        errEl.textContent = "Pickup from date cannot be after Return to date.";
        errEl.hidden = false;
        return;
    }

    if (state.ctrlList) state.ctrlList.abort();
    state.ctrlList = new AbortController();
    const rev = ++state.seqList;

    const listEl = $("#owl-list");
    listEl.replaceChildren(make("div", null, "skeleton"), make("div", null, "skeleton"));

    const params = new URLSearchParams({
        page: String(state.page),
        size: String(state.size)
    });
    if (state.status) params.set("status", state.status);
    if (state.equipmentId) params.set("equipmentId", state.equipmentId);
    if (state.startDateFrom) params.set("startDateFrom", state.startDateFrom);
    if (state.endDateTo) params.set("endDateTo", state.endDateTo);

    try {
        const data = await api(`${OWNER_WAITLIST_API}?${params.toString()}`, "GET", undefined, {
            signal: state.ctrlList.signal
        });
        if (rev !== state.seqList) return;

        const items = Array.isArray(data.items) ? data.items : [];
        if (!items.length) {
            const empty = make("div", null, "empty-panel");
            empty.append(
                make("h3", "No matching waitlist entries"),
                make("p", "When equipment is fully booked and students join the FIFO queue, their entries appear here.")
            );
            listEl.replaceChildren(empty);
        } else {
            listEl.replaceChildren(...items.map(renderWaitlistCard));
        }

        const totalPages = Math.max(1, data.totalPages || 1);
        $("#owl-page-info").textContent = `Page ${data.page + 1} of ${totalPages} · ${data.totalElements} entries`;
        $("#owl-prev").disabled = data.page <= 0;
        $("#owl-next").disabled = data.page + 1 >= totalPages;
    } catch (error) {
        if (error.name === "AbortError") return;
        const box = make("div", null, "empty-panel");
        box.append(make("strong", "Could not load waitlist"), make("p", error.message, "dialog-error"));
        listEl.replaceChildren(box);
    }
}

function bindEvents() {
    $("#owl-refresh-all").addEventListener("click", () => Promise.all([loadSummary(), loadWaitlist()]));
    for (const [sel, key] of [
        ["#owl-status", "status"],
        ["#owl-equipment", "equipmentId"],
        ["#owl-from", "startDateFrom"],
        ["#owl-to", "endDateTo"]
    ]) {
        $(sel).addEventListener("change", e => {
            state[key] = e.target.value;
            state.page = 0;
            loadWaitlist();
        });
    }
    $("#owl-reset").addEventListener("click", () => {
        state.status = "";
        state.equipmentId = "";
        state.startDateFrom = "";
        state.endDateTo = "";
        state.page = 0;
        $("#owl-status").value = "";
        $("#owl-equipment").value = "";
        $("#owl-from").value = "";
        $("#owl-to").value = "";
        loadWaitlist();
    });
    $("#owl-prev").addEventListener("click", () => {
        if (state.page > 0) {
            state.page -= 1;
            loadWaitlist();
        }
    });
    $("#owl-next").addEventListener("click", () => {
        state.page += 1;
        loadWaitlist();
    });
}

initVerifiedOwnerWorkspace("owner-waitlist", async () => {
    bindEvents();
    await loadEquipmentOptions();
    await Promise.all([loadSummary(), loadWaitlist()]);
});
