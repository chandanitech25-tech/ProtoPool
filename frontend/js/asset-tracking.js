import {api} from "./api.js";
import {bindModalControls, el, formatDateTime, initVerifiedOwnerWorkspace, inr, openModal, setBannerNotice, wireModalReturnFocus} from "./owner-shell.js";

const $ = s => document.querySelector(s);

async function openAssetModal(assetId, trigger) {
    const dialog = $("#trk-dialog");
    const body = $("#trk-modal-body");
    body.replaceChildren(el("p", "Loading forensic history…"));
    openModal(dialog, trigger);
    try {
        const d = await api(`/api/v1/owner/tracking/assets/${assetId}`);
        $("#trk-modal-title").textContent = `${d.asset.assetCode} · ${d.asset.equipmentName}`;
        const children = [
            el("p", `Status: ${d.asset.status} · Serial: ${d.asset.serialNumber || "—"} · Notes: ${d.conditionNotes || "None"}`, "metadata")
        ];
        const assigns = el("div", null, "section-stack");
        assigns.append(el("h3", "Rental Custody History"));
        if (!d.assignments.length) {
            assigns.append(el("p", "No rental custody assignments recorded yet.", "metadata"));
        } else {
            d.assignments.forEach(a => {
                assigns.append(el("div", `${a.bookingReference} · ${a.studentName} · ${a.startDate} → ${a.endDate} · ${a.bookingStatus}${a.returnCondition ? " · Condition: " + a.returnCondition : ""}`, "finding-row"));
            });
        }
        const maint = el("div", null, "section-stack");
        maint.append(el("h3", "Maintenance History"));
        if (!d.maintenanceHistory.length) {
            maint.append(el("p", "No maintenance tickets recorded for this asset.", "metadata"));
        } else {
            d.maintenanceHistory.forEach(m => {
                maint.append(el("div", `${m.status} (${m.sourceStatus}): ${m.issueDescription}${m.costInr != null ? " · " + inr.format(m.costInr) : ""}`, "finding-row"));
            });
        }
        children.push(assigns, maint);
        body.replaceChildren(...children);
    } catch (err) {
        body.replaceChildren(el("p", err.message, "notice error"));
    }
}

async function loadTracking() {
    const q = $("#trk-search").value.trim();
    const qs = q ? `?q=${encodeURIComponent(q)}` : "";
    try {
        const data = await api(`/api/v1/owner/tracking/workspace${qs}`);
        const k = data.kpis;
        const kpiCards = [
            ["Fleet Units", String(k.totalUnitsTracked)],
            ["Available Now", String(k.availableUnits)],
            ["Issued Custody", String(k.issuedUnits)],
            ["Overdue Rentals", String(k.overdueRentalsCount)],
            ["In Maintenance", String(k.maintenanceOrDamagedUnits)],
            ["30d Fleet Utilization", k.fleetUtilizationPct != null ? `${k.fleetUtilizationPct}%` : "N/A"]
        ];
        $("#trk-kpis").replaceChildren(...kpiCards.map(([l, v]) => {
            const art = el("article", null, "kpi-card");
            art.append(el("span", l, "kpi-label"), el("strong", v, "kpi-value"));
            return art;
        }));

        const holds = $("#trk-holds");
        if (!data.activeCustodyHolds.length) {
            holds.replaceChildren(el("p", "No equipment currently checked out in student custody.", "metadata"));
        } else {
            holds.replaceChildren(...data.activeCustodyHolds.map(h => {
                const row = el("article", null, `finding-row ${h.overdue ? "CRITICAL" : "PASS"}`);
                const head = el("div", null, "booking-panel-head");
                head.append(
                    el("strong", `${h.equipmentName} (x${h.quantity}) · ${h.bookingReference}`),
                    el("span", h.overdue ? `OVERDUE ${h.daysOverdue}d` : `Due ${h.endDate}`, "tz-chip")
                );
                row.append(head, el("p", `Holder: ${h.studentName} · Assets: ${h.assignedAssetCodes.length ? h.assignedAssetCodes.join(", ") : "Bulk allocation"}`, "metadata"));
                return row;
            }));
        }

        $("#trk-equip-body").replaceChildren(...data.equipmentRows.map(r => {
            const tr = el("tr");
            tr.append(
                el("td", r.equipmentName),
                el("td", r.categoryName),
                el("td", `${r.availableQuantity} / ${r.workingCapacity}`),
                el("td", String(r.issuedQuantity)),
                el("td", String(r.maintenanceUnits)),
                el("td", String(r.overdueBookingsCount)),
                el("td", r.utilizationRatePct != null ? `${r.utilizationRatePct}%` : "N/A"),
                el("td", inr.format(r.maintenanceCostInr || 0))
            );
            return tr;
        }));

        const assetsBody = $("#trk-assets-body");
        if (!data.assets.length) {
            const tr = el("tr");
            const td = el("td", "No serialized assets registered under matching criteria.", "metadata");
            td.colSpan = 7;
            tr.append(td);
            assetsBody.replaceChildren(tr);
        } else {
            assetsBody.replaceChildren(...data.assets.map(a => {
                const tr = el("tr");
                const btn = el("button", "Inspect Trail", "secondary");
                btn.type = "button";
                btn.addEventListener("click", e => openAssetModal(a.assetId, e.currentTarget));
                const tdBtn = el("td");
                tdBtn.append(btn);
                tr.append(
                    el("td", a.assetCode),
                    el("td", a.equipmentName),
                    el("td", a.status),
                    el("td", a.currentBookingReference ? `${a.currentCustodianName} (${a.currentBookingReference})` : "In Lab / Unassigned"),
                    el("td", String(a.completedRentalsCount)),
                    el("td", a.utilizationRatePct != null ? `${a.utilizationRatePct}%` : "0%"),
                    tdBtn
                );
                return tr;
            }));
        }

        const tl = $("#trk-timeline");
        if (!data.timeline.length) {
            tl.replaceChildren(el("p", "No movement or QR custody events logged yet.", "metadata"));
        } else {
            tl.replaceChildren(...data.timeline.map(ev => {
                const card = el("article", null, "finding-row");
                const head = el("div", null, "booking-panel-head");
                head.append(el("strong", `${ev.eventType} · ${ev.equipmentName}`), el("span", formatDateTime(ev.timestamp), "tz-chip"));
                card.append(head, el("p", `${ev.source} · Ref ${ev.referenceCode || "—"} · Actor: ${ev.actorName} — ${ev.summary}`, "metadata"));
                return card;
            }));
        }
    } catch (err) {
        setBannerNotice(err.message, true);
    }
}

initVerifiedOwnerWorkspace("asset-tracking", async () => {
    const dialog = $("#trk-dialog");
    if (dialog) {
        bindModalControls(dialog);
        wireModalReturnFocus(dialog);
    }
    $("#trk-refresh").addEventListener("click", loadTracking);
    $("#trk-search").addEventListener("input", () => loadTracking());
    await loadTracking();
});
