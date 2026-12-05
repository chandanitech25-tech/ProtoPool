import {api, ME} from "./api.js";

const $ = s => document.querySelector(s);
const inr = new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR", maximumFractionDigits: 2});

function el(tag, text, cls) {
    const n = document.createElement(tag);
    if (text !== undefined && text !== null) n.textContent = text;
    if (cls) n.className = cls;
    return n;
}

function setNotice(msg, err = false) {
    const n = $("#opt-notice");
    n.textContent = msg || "";
    n.classList.toggle("error", err);
}

function addSlotRow(slot = {}) {
    const row = el("div", null, "slot-row");
    row.innerHTML = `
        <label class="field">Slot Name
            <input name="slotName" maxlength="120" required>
        </label>
        <label class="field">Category (optional)
            <input name="preferredCategory" maxlength="100">
        </label>
        <label class="field">Keywords
            <input name="keyword" maxlength="160">
        </label>
        <label class="field">Qty
            <input name="quantity" type="number" min="1" max="20" value="1">
        </label>
        <label class="field">Priority (1-100)
            <input name="priorityScore" type="number" min="1" max="100" value="80">
        </label>
        <div class="booking-actions">
            <label class="chip-toggle"><input type="checkbox" name="required" checked> Req</label>
            <button type="button" class="quiet remove-slot">Remove</button>
        </div>
    `;
    row.querySelector('[name="slotName"]').value = slot.slotName || "";
    row.querySelector('[name="preferredCategory"]').value = slot.preferredCategory || "";
    row.querySelector('[name="keyword"]').value = slot.keyword || "";
    row.querySelector('[name="quantity"]').value = slot.quantity || 1;
    row.querySelector('[name="priorityScore"]').value = slot.priorityScore || (slot.required === false ? 50 : 90);
    row.querySelector('[name="required"]').checked = slot.required !== false;
    row.querySelector(".remove-slot").addEventListener("click", () => row.remove());
    $("#opt-slots").append(row);
}

function renderAlgoCard(container, res, isOptimal, includeDeposits) {
    container.replaceChildren();
    const head = el("div", null, "booking-panel-head");
    head.append(
        el("h2", res.algorithmLabel),
        el("span", `${res.executionTimeMicros} µs`, isOptimal ? "tag live" : "tz-chip")
    );
    const totalUpfront = res.totalUpfrontCostInr != null
        ? Number(res.totalUpfrontCostInr)
        : Number(res.totalRentalCostInr || 0) + Number(res.totalDepositCostInr || 0);
    const budgetCapNote = includeDeposits ? "rental + deposit" : "rental only";

    const stats = el("div", null, "compare-highlight");
    [
        ["Total Utility", `${res.totalUtilityScore}`, isOptimal ? "accent" : ""],
        ["Slots Covered", `${res.slotsCoveredCount} (Req ${res.allRequiredCovered ? "All" : res.requiredSlotsCoveredCount})`, ""],
        ["Rental Cost", inr.format(res.totalRentalCostInr || 0), ""],
        ["Refundable Deposit", inr.format(res.totalDepositCostInr || 0), ""],
        ["Total Upfront Cost", inr.format(totalUpfront), ""],
        [`Budget Remaining (${budgetCapNote})`, `${inr.format(res.remainingBudgetInr || 0)} (Used: ${inr.format(res.totalBudgetUsedInr || 0)})`, ""]
    ].forEach(([l, v, c]) => {
        const box = el("article", null, `metric-box ${c}`.trim());
        box.append(el("span", l, "label"), el("strong", v, "val"));
        stats.append(box);
    });

    const list = el("ul", null, "bullet-list");
    if (!res.selectedItems.length) {
        list.append(el("li", "No candidate equipment fitted within the specified rupee budget."));
    } else {
        for (const item of res.selectedItems) {
            const li = el("li");
            const a = el(
                "a",
                `${item.slotName}: ${item.equipmentName} [${item.categoryName}] (x${item.quantity}) — Rent ${inr.format(item.rentalCostInr)} · Deposit ${inr.format(item.depositInr)}`
            );
            a.href = `/equipment.html?id=${item.equipmentId}`;
            li.append(a);
            list.append(li);
        }
    }

    container.append(head, stats, list);
    const missingRequired = Array.isArray(res.missingRequiredSlots) ? res.missingRequiredSlots : [];
    const missingOptional = Array.isArray(res.missingOptionalSlots) ? res.missingOptionalSlots : [];
    const reqLine = el(
        "p",
        `Missing Required Components: ${missingRequired.length ? missingRequired.join(", ") : "None (all required slots covered)"}`,
        missingRequired.length ? "notice error" : "metadata"
    );
    const optLine = el(
        "p",
        `Missing Optional Components: ${missingOptional.length ? missingOptional.join(", ") : "None"}`,
        "metadata"
    );
    container.append(reqLine, optLine);

    if (res.estimatedSavingsVsPurchaseInr != null) {
        container.append(el("p", `Savings vs DB purchase ref: ${inr.format(res.estimatedSavingsVsPurchaseInr)}`, "disclaimer-note"));
    }
}

async function init() {
    try {
        await api(ME);
    } catch {
        const guard = $("#opt-auth-guard");
        guard.hidden = false;
        guard.innerHTML = `<p>Sign in to run the DSA Budget Optimizer against live campus availability.</p><a class="primary button-link" href="/login.html">Sign in</a>`;
        return;
    }

    $("#opt-main").hidden = false;
    const logout = $("#logout");
    logout.hidden = false;
    logout.addEventListener("click", async () => {
        await api("/api/v1/auth/logout", "POST").catch(() => {});
        location.replace("/login.html?signed-out");
    });

    const draftRaw = sessionStorage.getItem("protopool.optimizerDraft");
    if (draftRaw) {
        try {
            const draft = JSON.parse(draftRaw);
            sessionStorage.removeItem("protopool.optimizerDraft");
            if (draft.budgetInr != null) $("#opt-budget").value = draft.budgetInr;
            if (draft.rentalDays != null) $("#opt-days").value = draft.rentalDays;
            if (draft.startDate) $("#opt-start").value = draft.startDate;
            if (draft.endDate) $("#opt-end").value = draft.endDate;
            if (Array.isArray(draft.slots) && draft.slots.length) {
                draft.slots.forEach(s => addSlotRow(s));
            }
        } catch { /* ignore malformed draft */ }
    }
    if (!document.querySelector("#opt-slots .slot-row")) {
        addSlotRow({slotName: "Main Controller", preferredCategory: "Microcontrollers", keyword: "arduino esp32", quantity: 1, priorityScore: 100, required: true});
        addSlotRow({slotName: "Distance Sensor", preferredCategory: "Sensors", keyword: "ultrasonic sensor", quantity: 1, priorityScore: 85, required: true});
        addSlotRow({slotName: "Diagnostic Instrument", preferredCategory: "Laboratory Equipment", keyword: "multimeter", quantity: 1, priorityScore: 55, required: false});
    }

    $("#opt-add-slot").addEventListener("click", () => addSlotRow({required: false, priorityScore: 60}));

    $("#opt-form").addEventListener("submit", async e => {
        e.preventDefault();
        setNotice("");
        const slots = Array.from(document.querySelectorAll("#opt-slots .slot-row")).map((row, idx) => ({
            slotName: row.querySelector('[name="slotName"]').value.trim() || `Slot ${idx + 1}`,
            preferredCategory: row.querySelector('[name="preferredCategory"]').value.trim() || null,
            keyword: row.querySelector('[name="keyword"]').value.trim() || null,
            quantity: Math.max(1, Number.parseInt(row.querySelector('[name="quantity"]').value || "1", 10)),
            priorityScore: Math.max(1, Math.min(100, Number.parseInt(row.querySelector('[name="priorityScore"]').value || "70", 10))),
            required: row.querySelector('[name="required"]').checked
        }));

        try {
            const resp = await api("/api/v1/projects/optimize", "POST", {
                budgetInr: Number($("#opt-budget").value || 0),
                rentalDays: Number($("#opt-days").value || 7),
                startDate: $("#opt-start").value || null,
                endDate: $("#opt-end").value || null,
                includeDepositsInBudget: $("#opt-include-dep").checked,
                slots
            });

            $("#opt-results").hidden = false;
            const infBanner = $("#opt-infeasible-banner");
            if (resp.infeasibleRequiredBudget) {
                infBanner.hidden = false;
                infBanner.replaceChildren(
                    el("strong", "Budget below minimum required slots cost"),
                    el("p", `Minimum cost to cover all required slots is ${inr.format(resp.minimumRequiredSlotsCostInr || 0)} (budget entered: ${inr.format(resp.budgetInr)}). Showing best affordable partial selection.`)
                );
            } else {
                infBanner.hidden = true;
            }

            renderAlgoCard($("#opt-dp-card"), resp.dpOptimalResult, true, resp.includeDepositsInBudget);
            renderAlgoCard($("#opt-greedy-card"), resp.greedyHeuristicResult, false, resp.includeDepositsInBudget);

            $("#opt-complexity-time").textContent = resp.timeComplexityAnalysis;
            $("#opt-complexity-space").textContent = resp.spaceComplexityAnalysis;
            $("#opt-limitations").replaceChildren(...resp.algorithmicLimitations.map(l => el("li", l)));
            setNotice(`Optimization complete (quantization step: ₹${resp.discretizationStepInr}).`);
        } catch (err) {
            setNotice(err.message, true);
        }
    });
}

init();
