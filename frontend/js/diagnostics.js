import {api} from "./api.js";

const message = document.getElementById("diagnostic-message");
const result = document.getElementById("diagnostic-result");
const list = document.getElementById("diagnostic-fields");
const refresh = document.getElementById("refresh");

async function load() {
    refresh.disabled = true;
    result.hidden = true;
    list.replaceChildren();
    message.textContent = "Checking system health…";
    try {
        const data = await api("/api/v1/admin/diagnostics");
        const fields = [
            ["Application", data.application], ["Status", data.status], ["Profile", data.activeProfile],
            ["Java", data.javaVersion], ["Database", data.database?.engine],
            ["Database connection", data.database?.connected ? "Connected" : "Unavailable"]
        ];
        for (const [name, value] of fields) {
            const row = document.createElement("div");
            row.className = "fact";
            const label = document.createElement("dt");
            const detail = document.createElement("dd");
            label.textContent = name;
            detail.textContent = value ?? "Unavailable";
            row.append(label, detail);
            list.append(row);
        }
        result.hidden = false;
        message.textContent = "Diagnostics updated.";
    } catch (error) {
        message.textContent = error.status === 401 ? "Sign in with a platform administrator account." :
            error.status === 403 ? "Platform administrator access is required." : "Diagnostics could not be retrieved.";
    } finally {
        refresh.disabled = false;
    }
}

refresh.addEventListener("click", load);
load();
