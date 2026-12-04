import {api} from "./api.js";
import {el, initVerifiedOwnerWorkspace, inr, setBannerNotice} from "./owner-shell.js";

const $ = s => document.querySelector(s);

async function loadAnalytics() {
    try {
        const report = await api("/api/v1/owner/analytics/report");
        const s = report.summary;
        $("#ana-engine-chip").textContent = `Engine: ${s.engineUsed}`;
        $("#ana-disclaimer").textContent = `${s.revenueAccountingDisclaimer} · ${s.savingsAccountingNote}`;

        const kpiCards = [
            ["Total Bookings", String(s.totalBookings)],
            ["Est. Rental Value", inr.format(s.estimatedRentalRevenueInr || 0)],
            ["Deposits Held", inr.format(s.refundableDepositsHeldInr || 0)],
            ["Maintenance Spend", inr.format(s.maintenanceExpenditureInr || 0)],
            ["Fleet Utilization", s.fleetUtilizationPct != null ? `${s.fleetUtilizationPct}%` : "N/A"],
            ["Active Waitlist", String(s.activeWaitlistCount)],
            ["Verified Student Savings", s.verifiedStudentSavingsInr != null ? inr.format(s.verifiedStudentSavingsInr) : "N/A"]
        ];
        $("#ana-kpis").replaceChildren(...kpiCards.map(([l, v]) => {
            const card = el("article", null, "kpi-card");
            card.append(el("span", l, "kpi-label"), el("strong", v, "kpi-value"));
            return card;
        }));

        const catBars = $("#ana-cat-bars");
        if (!report.categoryDemand.length) {
            catBars.replaceChildren(el("p", "No listings or bookings available yet.", "metadata"));
        } else {
            const maxUnitDays = Math.max(1, ...report.categoryDemand.map(c => c.unitDaysRented || 0));
            catBars.replaceChildren(...report.categoryDemand.map(c => {
                const item = el("div", null, "bar-item");
                const meta = el("div", null, "bar-meta");
                meta.append(
                    el("strong", c.categoryName),
                    el("span", `${c.unitDaysRented} unit-days · ${c.bookingsCount} bookings · ${inr.format(c.estimatedRevenueInr || 0)}`)
                );
                const track = el("div", null, "bar-track");
                const fill = el("div", null, "bar-fill");
                const pct = Math.max(3, Math.round(((c.unitDaysRented || 0) / maxUnitDays) * 100));
                fill.style.width = `${c.unitDaysRented > 0 ? pct : 0}%`;
                track.append(fill);
                item.append(meta, track);
                return item;
            }));
        }

        const fcBox = $("#ana-forecast-box");
        const fc = report.forecast;
        const fcBanner = el("div", null, `verdict-banner ${fc.forecastAvailable ? "COMPATIBLE" : "INSUFFICIENT_INFO"}`);
        fcBanner.append(el("strong", `Forecast Status: ${fc.status}`), el("p", fc.message));
        const children = [fcBanner];
        if (fc.forecastAvailable && fc.projections.length) {
            children.push(el("p", `Model: ${fc.modelName} · Slope: ${fc.weeklyTrendSlopeUnitDays > 0 ? "+" : ""}${fc.weeklyTrendSlopeUnitDays} unit-days/week`, "metadata"));
            fc.projections.forEach(p => {
                children.push(el("div", `Week ${p.periodStart}: ${p.projectedUnitDays} projected unit-days (band ${p.lowerBoundUnitDays}–${p.upperBoundUnitDays})`, "finding-row"));
            });
        }
        fcBox.replaceChildren(...children);

        $("#ana-equip-body").replaceChildren(...report.equipmentPerformance.map(e => {
            const tr = el("tr");
            tr.append(
                el("td", e.equipmentName),
                el("td", e.categoryName),
                el("td", String(e.bookingsCount)),
                el("td", String(e.unitDaysRented)),
                el("td", e.utilizationPct != null ? `${e.utilizationPct}%` : "N/A"),
                el("td", String(e.waitlistCount)),
                el("td", inr.format(e.estimatedRevenueInr || 0)),
                el("td", inr.format(e.maintenanceCostInr || 0))
            );
            return tr;
        }));
    } catch (err) {
        setBannerNotice(err.message, true);
    }
}

initVerifiedOwnerWorkspace("owner-analytics", async () => {
    $("#ana-refresh").addEventListener("click", loadAnalytics);
    await loadAnalytics();
});
