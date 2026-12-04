import {api} from "./api.js";
import {
    WAITLIST_API,
    confirmDialog,
    formatDateTime,
    formatInr,
    highlightCurrentNav,
    initStudentNotificationBell,
    link,
    make,
    renderEquipmentImage,
    requireStudentSession,
    showToast,
    statusPill,
    wireSignOut
} from "./booking-shared.js";

const $ = sel => document.querySelector(sel);

const state = {
    page: 0,
    size: 8,
    status: "",
    sort: "newest"
};

let loadRevision = 0;

function showNotice(text, error = false) {
    const el = $("#waitlist-notice");
    el.textContent = text || "";
    el.className = error ? "notice error" : "notice";
}

function isNotificationOpen(entry) {
    if (entry.status !== "NOTIFIED") return false;
    if (!entry.expiresAt) return true;
    return new Date(entry.expiresAt).getTime() > Date.now();
}

function buildWaitlistCard(entry) {
    const card = make("article", null, "booking-item-card");
    card.dataset.waitlistId = String(entry.id);
    card.dataset.waitlistVersion = String(entry.version);

    const thumb = make("div", null, "booking-thumb");
    renderEquipmentImage(thumb, entry.equipmentId, entry.equipmentName, entry.imageKey);

    const meta = make("div", null, "booking-meta");
    const top = make("div", null, "booking-top");
    top.append(statusPill(entry.status));
    if (entry.status === "WAITING" && entry.queuePosition != null) {
        top.append(make("span", `FIFO Position #${entry.queuePosition}`, "booking-ref"));
    }

    const heading = make("h3");
    heading.append(link(entry.equipmentName, `/equipment.html?id=${encodeURIComponent(entry.equipmentId)}`));

    const details = make(
        "p",
        `${entry.startDate} → ${entry.endDate} (${entry.rentalDays} days) · Qty ${entry.requestedQuantity} · Owner: ${entry.ownerName}`,
        "metadata"
    );
    const joined = make("p", `Joined ${formatDateTime(entry.joinedAt)}`, "metadata");
    meta.append(top, heading, details, joined);

    if (entry.notifiedAt) {
        meta.append(make(
            "p",
            `Notified ${formatDateTime(entry.notifiedAt)} · Response deadline: ${formatDateTime(entry.expiresAt)}`,
            "reason-note"
        ));
    }

    if (entry.status === "NOTIFIED") {
        meta.append(make(
            "p",
            isNotificationOpen(entry)
                ? "Window open: click Convert to Booking to submit a PENDING booking request (availability is rechecked at conversion and does not guarantee a hold)."
                : "Response deadline has elapsed. This entry will expire on next sweep and cannot be converted.",
            "metadata"
        ));
    }

    const actions = make("div", null, "booking-card-actions");
    if (isNotificationOpen(entry)) {
        const convertBtn = make("button", "Convert to Booking", "primary");
        convertBtn.type = "button";
        convertBtn.dataset.action = "convert";
        actions.append(convertBtn);
    }
    if (entry.status === "WAITING" || entry.status === "NOTIFIED") {
        const leaveBtn = make("button", "Leave Waitlist", "quiet");
        leaveBtn.type = "button";
        leaveBtn.dataset.action = "leave";
        actions.append(leaveBtn);
    }
    if (entry.status === "CONVERTED") {
        actions.append(link("View in My Bookings", "/my-bookings.html", "secondary"));
    }

    card.append(thumb, meta, actions);
    return card;
}

async function loadWaitlist({clearNotice = true} = {}) {
    const rev = ++loadRevision;
    const listEl = $("#waitlist-list");
    listEl.replaceChildren(make("div", "Loading your waitlist queue…", "empty-panel"));
    if (clearNotice) showNotice("");

    const params = new URLSearchParams({
        page: String(state.page),
        size: String(state.size),
        sort: state.sort
    });
    if (state.status) params.set("status", state.status);

    try {
        const pageData = await api(WAITLIST_API + "?" + params.toString());
        if (rev !== loadRevision) return;

        if (!pageData.items.length) {
            const empty = make("div", null, "empty-panel");
            empty.append(
                make("h3", "No waitlist entries yet"),
                make("p", "When hardware is booked out for your chosen dates, you can join its FIFO waitlist directly on the equipment page."),
                link("Browse Equipment", "/marketplace.html", "primary")
            );
            listEl.replaceChildren(empty);
        } else {
            listEl.replaceChildren(...pageData.items.map(buildWaitlistCard));
        }

        const totalPages = Math.max(1, pageData.totalPages || 1);
        $("#waitlist-pages").hidden = totalPages <= 1;
        $("#wl-page-label").textContent = `Page ${pageData.page + 1} of ${totalPages}`;
        $("#wl-prev").disabled = pageData.page <= 0;
        $("#wl-next").disabled = pageData.page + 1 >= totalPages;
    } catch (error) {
        if (rev !== loadRevision) return;
        if (error.status === 401) {
            location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
            return;
        }
        showNotice(error.message, true);
        listEl.replaceChildren(make("div", error.message, "empty-panel"));
    }
}

async function init() {
    highlightCurrentNav();
    const profile = await requireStudentSession();
    if (!profile) return;
    wireSignOut("#logout");

    if (profile.role !== "STUDENT") {
        const guard = $("#waitlist-role-guard");
        guard.hidden = false;
        guard.replaceChildren(
            make("h2", "Student workspace only"),
            make("p", "My Waitlist is dedicated to student waitlist requests."),
            link("Go to Workspace", "/dashboard.html", "primary")
        );
        return;
    }

    $("#waitlist-view").hidden = false;
    await initStudentNotificationBell();

    $("#waitlist-filters").addEventListener("submit", e => {
        e.preventDefault();
        state.status = $("#wl-status").value;
        state.sort = $("#wl-sort").value || "newest";
        state.page = 0;
        loadWaitlist();
    });

    $("#wl-clear").addEventListener("click", () => {
        $("#waitlist-filters").reset();
        Object.assign(state, {page: 0, status: "", sort: "newest"});
        loadWaitlist();
    });

    $("#refresh-waitlist").addEventListener("click", () => loadWaitlist());
    $("#wl-prev").addEventListener("click", () => {
        if (state.page > 0) {
            state.page--;
            loadWaitlist();
        }
    });
    $("#wl-next").addEventListener("click", () => {
        state.page++;
        loadWaitlist();
    });

    $("#waitlist-list").addEventListener("click", async e => {
        const btn = e.target.closest("button[data-action]");
        if (!btn) return;
        const card = btn.closest("[data-waitlist-id]");
        if (!card) return;
        const wlId = card.dataset.waitlistId;
        const version = Number(card.dataset.waitlistVersion);
        const actionType = btn.dataset.action;

        if (actionType === "leave") {
            const answer = await confirmDialog({
                title: "Leave FIFO waitlist?",
                message: "Leaving removes you from this FIFO queue permanently and allows the next waiting student to be evaluated if notified.",
                confirmLabel: "Leave waitlist"
            });
            if (!answer.confirmed) return;

            btn.disabled = true;
            btn.textContent = "Leaving…";
            try {
                await api(`${WAITLIST_API}/${encodeURIComponent(wlId)}/leave`, "POST", {
                    version: Number.isFinite(version) ? version : null
                });
                showToast("Removed from waitlist queue.");
                await Promise.all([loadWaitlist(), initStudentNotificationBell()]);
            } catch (error) {
                showToast(error.message, "error");
                showNotice(error.message, true);
                btn.disabled = false;
                btn.textContent = "Leave Waitlist";
            }
            return;
        }

        if (actionType === "convert") {
            btn.disabled = true;
            btn.textContent = "Converting…";
            try {
                const converted = await api(`${WAITLIST_API}/${encodeURIComponent(wlId)}/convert`, "POST", {
                    version: Number.isFinite(version) ? version : null
                });
                const bk = converted.booking;
                showNotice(
                    `Converted into PENDING booking ${bk.bookingReference} (${formatInr(bk.totalEstimatedAmount)}). Owner approval is still required.`
                );
                showToast(`Booking ${bk.bookingReference} created (PENDING approval).`);
                await Promise.all([loadWaitlist({clearNotice: false}), initStudentNotificationBell()]);
            } catch (error) {
                showNotice(error.message, true);
                showToast(error.message, "error");
                btn.disabled = false;
                btn.textContent = "Convert to Booking";
            }
        }
    });

    await loadWaitlist();
}

init();
