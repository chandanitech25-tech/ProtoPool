import {api, ME} from "./api.js";

const $ = s => document.querySelector(s);

const PRESETS = {
    ARDUINO_UNO: {
        name: "Arduino Uno R3 (Preset)",
        controllerFamily: "ARDUINO_AVR",
        operatingVoltageV: 5.0,
        supplyVoltageMinV: 7.0,
        supplyVoltageMaxV: 12.0,
        logicLevelV: 5.0,
        currentDrawMa: 50,
        maxOutputCurrentMa: 400,
        communicationInterfaces: ["UART", "I2C", "SPI", "PWM", "ANALOG", "GPIO"],
        gpioPinsAvailable: 14,
        connectorType: "HEADER_PINS"
    },
    ESP32: {
        name: "ESP32 DevKitC (Preset)",
        controllerFamily: "ESP32",
        operatingVoltageV: 3.3,
        supplyVoltageMinV: 4.5,
        supplyVoltageMaxV: 5.5,
        logicLevelV: 3.3,
        currentDrawMa: 160,
        maxOutputCurrentMa: 500,
        communicationInterfaces: ["I2C", "SPI", "UART", "PWM", "ANALOG", "GPIO", "WIFI", "BLE"],
        gpioPinsAvailable: 24,
        connectorType: "HEADER_PINS"
    },
    RPI4: {
        name: "Raspberry Pi 4B (Preset)",
        controllerFamily: "RASPBERRY_PI",
        operatingVoltageV: 5.0,
        supplyVoltageMinV: 4.75,
        supplyVoltageMaxV: 5.25,
        logicLevelV: 3.3,
        currentDrawMa: 600,
        maxOutputCurrentMa: 1200,
        communicationInterfaces: ["I2C", "SPI", "UART", "PWM", "GPIO", "USB"],
        gpioPinsAvailable: 26,
        connectorType: "HEADER_PINS"
    },
    ANALOG_SOIL: {
        name: "Analog Capacitive Moisture Sensor (5V)",
        controllerFamily: "PERIPHERAL",
        operatingVoltageV: 5.0,
        supplyVoltageMinV: 4.5,
        supplyVoltageMaxV: 5.5,
        logicLevelV: 5.0,
        currentDrawMa: 15,
        communicationInterfaces: ["ANALOG"],
        gpioPinsRequired: 1,
        connectorType: "HEADER_PINS"
    },
    L298N: {
        name: "L298N Dual H-Bridge Motor Driver",
        controllerFamily: "MOTOR_DRIVER",
        operatingVoltageV: 5.0,
        supplyVoltageMinV: 5.0,
        supplyVoltageMaxV: 35.0,
        logicLevelV: 5.0,
        currentDrawMa: 40,
        communicationInterfaces: ["PWM", "GPIO"],
        gpioPinsRequired: 4,
        motorType: "DC",
        driverMaxVoltageV: 35.0,
        driverMaxCurrentA: 2.0,
        connectorType: "TERMINAL_BLOCK"
    },
    LIPO_12V: {
        name: "12V 3S LiPo Pack (2200mAh)",
        controllerFamily: "POWER_MODULE",
        operatingVoltageV: 11.1,
        maxOutputCurrentMa: 5000,
        powerSourceType: "LIPO_3S",
        connectorType: "XT60"
    }
};

let selectedEquipment = [];
let customComponents = [];
let catalogItems = [];

function el(tag, text, cls) {
    const n = document.createElement(tag);
    if (text !== undefined && text !== null) n.textContent = text;
    if (cls) n.className = cls;
    return n;
}

function renderSelected() {
    const eqList = $("#cmp-selected-listings");
    if (!selectedEquipment.length) {
        eqList.replaceChildren(el("li", "No marketplace listings selected yet.", "metadata"));
    } else {
        eqList.replaceChildren(...selectedEquipment.map(item => {
            const li = el("li", `${item.name} (${item.categoryName}) `);
            const rm = el("button", "Remove", "quiet");
            rm.type = "button";
            rm.addEventListener("click", () => {
                selectedEquipment = selectedEquipment.filter(e => e.id !== item.id);
                renderSelected();
            });
            li.append(rm);
            return li;
        }));
    }

    const custList = $("#cmp-custom-list");
    if (!customComponents.length) {
        custList.replaceChildren(el("li", "No ad-hoc preset components added.", "metadata"));
    } else {
        custList.replaceChildren(...customComponents.map((c, idx) => {
            const li = el("li", `${c.name} (${c.logicLevelV ? c.logicLevelV + "V logic" : "spec"}) `);
            const rm = el("button", "Remove", "quiet");
            rm.type = "button";
            rm.addEventListener("click", () => {
                customComponents.splice(idx, 1);
                renderSelected();
            });
            li.append(rm);
            return li;
        }));
    }
}

function renderReport(res) {
    $("#cmp-results").hidden = false;
    const verdict = $("#cmp-verdict");
    verdict.className = `verdict-banner ${res.status}`;
    verdict.replaceChildren(
        el("strong", `Verdict: ${res.status}`),
        el("p", res.summary)
    );

    const kpis = [
        ["Components Checked", String(res.totalComponentsChecked)],
        ["Incompatible Conflicts", String(res.incompatibleCount)],
        ["Insufficient COA Info", String(res.insufficientInfoCount)],
        ["GPIO Budget", res.totalGpioRequired != null || res.totalGpioAvailable != null
            ? `${res.totalGpioRequired ?? 0} req / ${res.totalGpioAvailable ?? "—"} avail` : "N/A"],
        ["Current Budget", res.totalCurrentDrawMa != null || res.maxSupplyCurrentMa != null
            ? `${res.totalCurrentDrawMa ?? 0} mA / ${res.maxSupplyCurrentMa ?? "—"} mA` : "N/A"]
    ];
    $("#cmp-kpis").replaceChildren(...kpis.map(([l, v]) => {
        const box = el("article", null, "metric-box");
        box.append(el("span", l, "label"), el("strong", v, "val"));
        return box;
    }));

    $("#cmp-findings").replaceChildren(...res.findings.map(f => {
        const card = el("article", null, `finding-row ${f.severity}`);
        const head = el("div", null, "booking-panel-head");
        head.append(el("strong", f.title), el("span", `${f.status} · ${f.ruleCode}`, "tz-chip"));
        card.append(head, el("p", f.explanation));
        return card;
    }));

    $("#cmp-audit-body").replaceChildren(...res.componentAudits.map(a => {
        const tr = el("tr");
        tr.append(
            el("td", a.componentName),
            el("td", a.roleSummary),
            el("td", a.completeCoaMetadata ? "Complete" : "Partial / Missing"),
            el("td", a.missingFields.length ? a.missingFields.join(", ") : "None")
        );
        return tr;
    }));
    $("#cmp-disclaimer").textContent = res.engineeringDisclaimer;
}

async function init() {
    try {
        await api(ME);
    } catch {
        const g = $("#cmp-auth-guard");
        g.hidden = false;
        g.innerHTML = `<p>Sign in to run COA hardware compatibility inspections on catalog and custom components.</p><a class="primary button-link" href="/login.html">Sign in</a>`;
        return;
    }

    $("#cmp-main").hidden = false;
    const logout = $("#logout");
    logout.hidden = false;
    logout.addEventListener("click", async () => {
        await api("/api/v1/auth/logout", "POST").catch(() => {});
        location.replace("/login.html?signed-out");
    });

    try {
        const browse = await api("/api/v1/equipment?size=60");
        catalogItems = browse.items || [];
        const sel = $("#cmp-catalog-select");
        sel.replaceChildren(...catalogItems.map(item => {
            const opt = el("option", `${item.name} (${item.categoryName})`);
            opt.value = String(item.id);
            return opt;
        }));
    } catch { /* catalog optional */ }

    const draftRaw = sessionStorage.getItem("protopool.compatDraftIds");
    if (draftRaw) {
        try {
            const ids = JSON.parse(draftRaw);
            sessionStorage.removeItem("protopool.compatDraftIds");
            selectedEquipment = catalogItems.filter(c => ids.includes(c.id));
        } catch { /* ignore */ }
    }
    renderSelected();

    $("#cmp-add-listing").addEventListener("click", () => {
        const id = Number($("#cmp-catalog-select").value);
        const found = catalogItems.find(i => i.id === id);
        if (found && !selectedEquipment.some(e => e.id === found.id)) {
            selectedEquipment.push(found);
            renderSelected();
        }
    });

    for (const btn of document.querySelectorAll(".preset-btn")) {
        btn.addEventListener("click", () => {
            const preset = PRESETS[btn.dataset.preset];
            if (preset) {
                customComponents.push({...preset});
                renderSelected();
            }
        });
    }

    $("#cmp-clear-btn").addEventListener("click", () => {
        selectedEquipment = [];
        customComponents = [];
        $("#cmp-results").hidden = true;
        renderSelected();
    });

    $("#cmp-run-btn").addEventListener("click", async () => {
        $("#cmp-notice").textContent = "";
        try {
            const resp = await api("/api/v1/projects/compatibility-check", "POST", {
                equipmentIds: selectedEquipment.map(e => e.id),
                customComponents,
                levelShifterIncluded: $("#cmp-level-shifter").checked
            });
            renderReport(resp);
        } catch (err) {
            $("#cmp-notice").textContent = err.message;
            $("#cmp-notice").classList.add("error");
        }
    });
}

init();
