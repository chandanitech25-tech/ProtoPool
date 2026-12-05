import {api, ME} from "./api.js";

const $ = s => document.querySelector(s);
const inr = new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR", maximumFractionDigits: 2});

let templates = [];
let selectedTemplateKey = "AUTONOMOUS_ROVER";
let lastGenerated = null;
let currentUser = null;

function el(tag, text, cls) {
    const n = document.createElement(tag);
    if (text !== undefined && text !== null) n.textContent = text;
    if (cls) n.className = cls;
    return n;
}

function setNotice(msg, err = false) {
    const n = $("#pb-notice");
    if (!n) return;
    n.textContent = msg || "";
    n.classList.toggle("error", err);
}

function addSlotRow(slot = {}) {
    const wrap = $("#pb-slots");
    const row = el("div", null, "slot-row");
    row.innerHTML = `
        <label class="field">Slot Name
            <input name="slotName" maxlength="120" required value="">
        </label>
        <label class="field">Category (optional)
            <input name="preferredCategory" maxlength="100" value="">
        </label>
        <label class="field">Search Keywords
            <input name="keyword" maxlength="160" value="">
        </label>
        <label class="field">Qty
            <input name="quantity" type="number" min="1" max="20" value="1">
        </label>
        <label class="field">Buy Ref ₹
            <input name="userPurchasePriceInr" type="number" min="0" step="10" placeholder="Optional">
        </label>
        <div class="booking-actions">
            <label class="chip-toggle"><input type="checkbox" name="required" checked> Req</label>
            <button type="button" class="quiet remove-slot" aria-label="Remove slot">Remove</button>
        </div>
    `;
    row.querySelector('[name="slotName"]').value = slot.slotName || "";
    row.querySelector('[name="preferredCategory"]').value = slot.preferredCategory || "";
    row.querySelector('[name="keyword"]').value = Array.isArray(slot.searchKeywords)
        ? slot.searchKeywords.join(" ")
        : (slot.keyword || "");
    row.querySelector('[name="quantity"]').value = slot.defaultQuantity || slot.quantity || 1;
    row.querySelector('[name="required"]').checked = slot.required !== false;
    if (slot.userPurchasePriceInr != null) {
        row.querySelector('[name="userPurchasePriceInr"]').value = slot.userPurchasePriceInr;
    }
    row.querySelector(".remove-slot").addEventListener("click", () => row.remove());
    wrap.append(row);
}

function selectTemplate(key) {
    selectedTemplateKey = key;
    for (const btn of document.querySelectorAll(".template-btn")) {
        btn.setAttribute("aria-pressed", String(btn.dataset.key === key));
    }
    const tpl = templates.find(t => t.templateKey === key);
    if (!tpl) {
        $("#pb-title").value = "Custom Robotics Prototype";
        $("#pb-category").value = "Custom Robotics";
        $("#pb-slots").replaceChildren();
        addSlotRow({slotName: "Main Controller", preferredCategory: "Microcontrollers", keyword: "arduino esp32", quantity: 1, required: true});
        return;
    }
    $("#pb-title").value = tpl.title;
    $("#pb-category").value = tpl.projectCategory;
    $("#pb-budget").value = Number(tpl.suggestedBudgetInr || 1500);
    $("#pb-days").value = tpl.defaultRentalDays || 7;
    $("#pb-notes").value = tpl.summary || "";
    $("#pb-slots").replaceChildren();
    tpl.slots.forEach(s => addSlotRow(s));
}

function collectCustomSlots() {
    return Array.from(document.querySelectorAll("#pb-slots .slot-row")).map((row, idx) => {
        const slotName = row.querySelector('[name="slotName"]').value.trim();
        const preferredCategory = row.querySelector('[name="preferredCategory"]').value.trim();
        const keyword = row.querySelector('[name="keyword"]').value.trim();
        const quantity = Math.max(1, Number.parseInt(row.querySelector('[name="quantity"]').value || "1", 10));
        const required = row.querySelector('[name="required"]').checked;
        const purchaseRaw = row.querySelector('[name="userPurchasePriceInr"]').value.trim();
        return {
            slotName: slotName || `Component ${idx + 1}`,
            preferredCategory: preferredCategory || null,
            keyword: keyword || null,
            quantity,
            required,
            priorityScore: required ? 90 : 50,
            userPurchasePriceInr: purchaseRaw ? Number(purchaseRaw) : null
        };
    }).filter(s => s.slotName);
}

function renderGenerated(resp) {
    lastGenerated = resp;
    $("#pb-results").hidden = false;
    $("#pb-save-btn").disabled = !currentUser || currentUser.role !== "STUDENT";

    const missingRequired = resp.bomItems.filter(i => i.required && i.unmetSlot);
    const missingOptional = resp.bomItems.filter(i => !i.required && i.unmetSlot);
    const planComplete = missingRequired.length === 0;
    const totalReq = resp.bomItems.filter(i => i.required).length;
    const matchedReq = totalReq - missingRequired.length;

    const cmp = resp.costComparison;
    $("#pb-cost-note").textContent = cmp.purchaseComparisonNote;

    const metrics = [
        ["Plan Status", planComplete ? `Complete (${matchedReq}/${totalReq} Req)` : `Incomplete (${missingRequired.length} Req Missing)`, planComplete ? "accent" : "warn"],
        ["Estimated Rental", inr.format(cmp.estimatedRentalSubtotalInr || 0), cmp.withinTargetBudget ? "accent" : "warn"],
        ["Refundable Deposits", inr.format(cmp.estimatedDepositTotalInr || 0), ""],
        ["Total Upfront Cost", inr.format(cmp.estimatedOutlayWithDepositInr || 0), ""],
        ["Sourced Purchase Total", cmp.sourcedPurchaseTotalInr != null ? inr.format(cmp.sourcedPurchaseTotalInr) : "Not recorded", ""],
        ["Rental Savings", cmp.rentalSavingsVsPurchaseInr != null ? inr.format(cmp.rentalSavingsVsPurchaseInr) : "N/A", "accent"]
    ];
    $("#pb-metrics").replaceChildren(...metrics.map(([lbl, val, cls]) => {
        const box = el("article", null, `metric-box ${cls}`.trim());
        box.append(el("span", lbl, "label"), el("strong", val, "val"));
        return box;
    }));

    const compatWrap = $("#pb-compat-banner");
    compatWrap.replaceChildren();
    const statusBanner = el("div", null, `verdict-banner ${planComplete ? "COMPATIBLE" : "INCOMPATIBLE"}`);
    statusBanner.append(
        el("strong", planComplete ? "Complete Project BOM Matched" : "Incomplete Project BOM — Unmatched Required Component(s)"),
        el("p", planComplete
            ? `All ${totalReq} required component slot(s) matched (${missingOptional.length ? `missing optional: ${missingOptional.map(i => i.slotName).join(", ")}` : "all optional slots covered too"}).`
            : `Missing required: ${missingRequired.map(i => i.slotName).join(", ")}${missingOptional.length ? ` · Missing optional: ${missingOptional.map(i => i.slotName).join(", ")}` : ""}`)
    );
    compatWrap.append(statusBanner);
    if (resp.compatibilityPreview) {
        const c = resp.compatibilityPreview;
        const banner = el("div", null, `verdict-banner ${c.status}`);
        banner.append(
            el("strong", `COA Compatibility Preview: ${c.status}`),
            el("p", c.summary)
        );
        compatWrap.append(banner);
    }

    const body = $("#pb-bom-body");
    body.replaceChildren(...resp.bomItems.map(item => {
        const tr = el("tr");
        const m = item.recommendedMatch;
        const tdSlot = el("td");
        tdSlot.append(el("strong", item.slotName), el("div", item.required ? "Required" : "Optional", "metadata"));

        const tdMatch = el("td");
        if (m) {
            const availTag = m.dateAvailable === true
                ? " · Available on selected dates"
                : m.dateAvailable === false ? " · Unavailable on selected dates" : "";
            tdMatch.append(el("strong", m.equipmentName), el("div", `${m.categoryName} · ${m.ownerName} · Stock ${m.availableStock}${availTag}`, "metadata"));
            if (item.alternatives && item.alternatives.length) {
                tdMatch.append(el("div", `Alt: ${item.alternatives.map(a => `${a.equipmentName} (${inr.format(a.dailyRate)}/day)`).join(", ")}`, "metadata"));
            }
        } else {
            tdMatch.append(el("span", item.guidanceNote, "metadata"));
        }

        const tdQty = el("td", String(item.quantity));
        const tdRent = el("td", m ? inr.format(m.rentalSubtotalForPlan) : "—");
        const tdDep = el("td", m ? inr.format(Number(m.unitDeposit) * item.quantity) : "—");
        const purVal = item.userEnteredPurchasePriceInr != null
            ? item.userEnteredPurchasePriceInr
            : (m ? m.referencePurchasePriceInr : null);
        const tdPur = el("td", purVal != null ? inr.format(Number(purVal) * item.quantity) : "Not set");

        const tdAct = el("td");
        if (m) {
            const link = el("a", "Rent / Inspect", "secondary button-link");
            link.href = `/equipment.html?id=${m.equipmentId}`;
            tdAct.append(link);
        } else {
            tdAct.textContent = "Custom sourcing";
        }
        tr.append(tdSlot, tdMatch, tdQty, tdRent, tdDep, tdPur, tdAct);
        return tr;
    }));
}

async function loadSavedPlans() {
    const list = $("#pb-saved-list");
    if (!currentUser || currentUser.role !== "STUDENT") {
        list.replaceChildren(el("p", "Sign in with a verified student account to persist and manage saved BOM plans.", "metadata"));
        return;
    }
    try {
        const plans = await api("/api/v1/projects");
        if (!plans.length) {
            list.replaceChildren(el("p", "No saved project plans yet. Generate a BOM above and click Save Plan to Account.", "metadata"));
            return;
        }
        list.replaceChildren(...plans.map(plan => {
            const card = el("article", null, "finding-row");
            const missingReqCount = plan.items.filter(i => i.requiredItem && i.equipmentId == null).length;
            const completeness = missingReqCount === 0 ? "Complete BOM" : `Incomplete (${missingReqCount} req missing)`;
            const head = el("div", null, "booking-panel-head");
            head.append(
                el("strong", `${plan.title} (${plan.projectCategory})`),
                el("span", `${completeness} · ${plan.rentalDays} days · Rent ${inr.format(plan.estimatedRentalSubtotal)} · Deposit ${inr.format(plan.estimatedDepositTotal || 0)} · Budget ${inr.format(plan.targetBudgetInr)}`, "tz-chip")
            );
            const meta = el("p", `${plan.items.length} BOM components · COA Status: ${plan.compatibilityStatus} · Savings: ${plan.estimatedSavingsInr != null ? inr.format(plan.estimatedSavingsInr) : "No purchase ref"}`, "metadata");
            const itemList = el("ul", null, "bullet-list");
            for (const item of plan.items) {
                const statusTxt = item.equipmentId != null
                    ? `${item.equipmentName} (x${item.quantity}) — ${inr.format(item.lineRentalSubtotalInr)}`
                    : `Unmatched (${item.requiredItem ? "Required" : "Optional"})`;
                itemList.append(el("li", `${item.componentSlot}: ${statusTxt}`));
            }
            const actions = el("div", null, "booking-actions");

            const openOptimizerBtn = el("button", "Load into Optimizer", "secondary");
            openOptimizerBtn.type = "button";
            openOptimizerBtn.addEventListener("click", () => {
                sessionStorage.setItem("protopool.optimizerDraft", JSON.stringify({
                    budgetInr: plan.targetBudgetInr,
                    rentalDays: plan.rentalDays,
                    slots: plan.items.map(i => ({
                        slotName: i.componentSlot,
                        preferredCategory: i.categoryName,
                        keyword: i.equipmentName || i.componentSlot,
                        quantity: i.quantity,
                        required: i.requiredItem
                    }))
                }));
                location.href = "/budget-optimizer.html";
            });

            const delBtn = el("button", "Delete", "quiet");
            delBtn.type = "button";
            delBtn.addEventListener("click", async () => {
                try {
                    await api(`/api/v1/projects/${plan.id}`, "DELETE");
                    setNotice("Project plan deleted.");
                    await loadSavedPlans();
                } catch (err) {
                    setNotice(err.message, true);
                }
            });

            actions.append(openOptimizerBtn, delBtn);
            card.append(head, meta, itemList, actions);
            return card;
        }));
    } catch (err) {
        list.replaceChildren(el("p", err.message, "metadata"));
    }
}

async function init() {
    try {
        currentUser = await api(ME);
    } catch {
        const guard = $("#pb-auth-guard");
        guard.hidden = false;
        guard.innerHTML = `<p>Please sign in as a student to generate, optimize, and save robotics project plans.</p><a class="primary button-link" href="/login.html">Sign in</a>`;
        return;
    }

    $("#pb-main").hidden = false;
    const logout = $("#logout");
    logout.hidden = false;
    logout.addEventListener("click", async () => {
        await api("/api/v1/auth/logout", "POST").catch(() => {});
        location.replace("/login.html?signed-out");
    });

    templates = await api("/api/v1/engineering/templates");
    const tplWrap = $("#pb-templates");
    const buttons = templates.map(t => {
        const b = el("button", null, "template-btn");
        b.type = "button";
        b.dataset.key = t.templateKey;
        b.append(el("strong", t.title), el("span", `${t.projectCategory} · Suggested budget ${inr.format(t.suggestedBudgetInr)}`));
        b.addEventListener("click", () => selectTemplate(t.templateKey));
        return b;
    });
    const customBtn = el("button", null, "template-btn");
    customBtn.type = "button";
    customBtn.dataset.key = "CUSTOM_PROJECT";
    customBtn.append(el("strong", "Custom Robotics Build"), el("span", "Define custom slots and search requirements from scratch"));
    customBtn.addEventListener("click", () => selectTemplate("CUSTOM_PROJECT"));
    buttons.push(customBtn);
    tplWrap.replaceChildren(...buttons);

    selectTemplate(templates[0]?.templateKey || "CUSTOM_PROJECT");
    await loadSavedPlans();

    $("#pb-add-slot").addEventListener("click", () => addSlotRow());
    $("#pb-refresh-saved").addEventListener("click", loadSavedPlans);

    $("#pb-form").addEventListener("submit", async e => {
        e.preventDefault();
        setNotice("");
        const slots = collectCustomSlots();
        const startDate = $("#pb-start").value || null;
        const endDate = $("#pb-end").value || null;
        try {
            const resp = await api("/api/v1/projects/generate", "POST", {
                templateKey: selectedTemplateKey,
                projectTitle: $("#pb-title").value.trim(),
                projectCategory: $("#pb-category").value.trim(),
                requirementsNotes: $("#pb-notes").value.trim() || null,
                targetBudgetInr: Number($("#pb-budget").value || 0),
                rentalDays: Number($("#pb-days").value || 7),
                startDate,
                endDate,
                customSlots: slots
            });
            renderGenerated(resp);
            setNotice("BOM matched against live ProtoPool marketplace inventory.");
        } catch (err) {
            setNotice(err.message, true);
        }
    });

    $("#pb-save-btn").addEventListener("click", async () => {
        if (!lastGenerated) return;
        try {
            const items = lastGenerated.bomItems.map(i => ({
                componentSlot: i.slotName,
                equipmentId: i.recommendedMatch ? i.recommendedMatch.equipmentId : null,
                customItemName: i.recommendedMatch ? i.recommendedMatch.equipmentName : i.slotName,
                quantity: i.quantity,
                requiredItem: i.required,
                userPurchasePriceInr: i.userEnteredPurchasePriceInr,
                notes: i.guidanceNote
            }));
            await api("/api/v1/projects", "POST", {
                title: lastGenerated.projectTitle,
                templateKey: lastGenerated.templateKey,
                projectCategory: lastGenerated.projectCategory,
                requirementsNotes: lastGenerated.requirementsNotes,
                targetBudgetInr: lastGenerated.targetBudgetInr,
                rentalDays: lastGenerated.rentalDays,
                plannedStartDate: lastGenerated.startDate,
                plannedEndDate: lastGenerated.endDate,
                optimizerMode: "MANUAL",
                compatibilityStatus: lastGenerated.compatibilityPreview ? lastGenerated.compatibilityPreview.status : "NOT_CHECKED",
                items
            });
            setNotice("Project plan saved to your student workspace.");
            await loadSavedPlans();
        } catch (err) {
            setNotice(err.message, true);
        }
    });

    $("#pb-send-optimizer").addEventListener("click", () => {
        if (!lastGenerated) return;
        sessionStorage.setItem("protopool.optimizerDraft", JSON.stringify({
            budgetInr: lastGenerated.targetBudgetInr,
            rentalDays: lastGenerated.rentalDays,
            startDate: lastGenerated.startDate,
            endDate: lastGenerated.endDate,
            slots: collectCustomSlots()
        }));
        location.href = "/budget-optimizer.html";
    });

    $("#pb-send-compat").addEventListener("click", () => {
        if (!lastGenerated) return;
        const eqIds = lastGenerated.bomItems
            .filter(i => i.recommendedMatch)
            .map(i => i.recommendedMatch.equipmentId);
        sessionStorage.setItem("protopool.compatDraftIds", JSON.stringify(eqIds));
        location.href = "/compatibility-checker.html";
    });
}

init();
