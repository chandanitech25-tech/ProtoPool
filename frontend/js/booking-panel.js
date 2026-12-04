import {api} from "./api.js";
import {
    BOOKINGS_API,
    WAITLIST_API,
    actionButton,
    addDays,
    debounce,
    diffDays,
    formatInr,
    istTodayString,
    link,
    make,
    showToast,
    statusPill
} from "./booking-shared.js";

/**
 * Wires the interactive date-based availability checker, dynamic quotation breakdown,
 * PENDING student booking request workflow, and FIFO waitlist joining on equipment.html.
 */
export async function mountBookingPanel(item) {
    const panel = document.querySelector("#booking-panel");
    const form = document.querySelector("#booking-form");
    if (!panel || !form) return;

    const startInput = document.querySelector("#bk-start");
    const endInput = document.querySelector("#bk-end");
    const qtyInput = document.querySelector("#bk-qty");
    const durationEl = document.querySelector("#bk-duration");
    const tzChip = document.querySelector("#bk-timezone");
    const availBox = document.querySelector("#bk-avail-box");
    const quoteCard = document.querySelector("#bk-quote-card");
    const notesInput = document.querySelector("#bk-notes");
    const roleNote = document.querySelector("#bk-role-note");
    const submitBtn = document.querySelector("#bk-submit-btn");
    const waitlistBtn = document.querySelector("#wl-join-btn");
    const signinLink = document.querySelector("#bk-signin-link");
    const outcomeBox = document.querySelector("#bk-outcome");

    const todayIst = istTodayString();
    startInput.min = todayIst;
    startInput.value = addDays(todayIst, 1);
    endInput.min = addDays(startInput.value, 1);
    endInput.value = addDays(todayIst, 3);
    qtyInput.max = String(Math.max(1, item.quantity || 1000));

    let viewerRole = null;
    let authenticated = false;
    let currentAvailability = null;
    let activeController = null;
    let checkSequence = 0;
    let submitting = false;

    async function loadViewerRole() {
        try {
            const session = await api("/api/v1/auth/session");
            if (!session?.authenticated) {
                authenticated = false;
                viewerRole = null;
                return;
            }
            const me = await api("/api/v1/users/me");
            authenticated = true;
            viewerRole = me.role;
        } catch {
            authenticated = false;
            viewerRole = null;
        }
    }

    function updateActionButtons() {
        const isStudent = authenticated && viewerRole === "STUDENT";
        const avail = currentAvailability;
        const canQuery = Boolean(avail);
        const fulfillable = Boolean(avail?.fulfillable);

        if (!authenticated) {
            signinLink.href = "/login.html?next=" + encodeURIComponent(location.pathname + location.search);
            signinLink.hidden = false;
            submitBtn.hidden = true;
            waitlistBtn.hidden = true;
            roleNote.hidden = true;
            return;
        }

        signinLink.hidden = true;
        if (!isStudent) {
            submitBtn.hidden = false;
            submitBtn.disabled = true;
            waitlistBtn.hidden = true;
            roleNote.textContent = "Only active STUDENT accounts can submit rental requests or join waitlists.";
            roleNote.hidden = false;
            return;
        }

        roleNote.hidden = true;
        if (!canQuery) {
            submitBtn.hidden = false;
            submitBtn.disabled = true;
            waitlistBtn.hidden = true;
            return;
        }

        if (fulfillable) {
            submitBtn.hidden = false;
            submitBtn.disabled = submitting;
            waitlistBtn.hidden = true;
        } else {
            submitBtn.hidden = true;
            waitlistBtn.hidden = false;
            const qty = Number(qtyInput.value);
            const workingMax = Math.max(avail.workingCapacity || 0, item.quantity || 0);
            waitlistBtn.disabled = submitting || !(qty >= 1 && qty <= workingMax);
        }
    }

    function validateInputs() {
        const start = startInput.value;
        const end = endInput.value;
        const qty = Number(qtyInput.value);
        startInput.setCustomValidity("");
        endInput.setCustomValidity("");
        qtyInput.setCustomValidity("");

        if (!start || !end) return {valid: false, message: "Select both pickup and return dates."};
        if (start < todayIst) {
            return {valid: false, message: `Pickup date cannot be before today (${todayIst} IST).`};
        }
        const days = diffDays(start, end);
        if (days < 1) {
            return {valid: false, message: "Return date must be at least 1 day after pickup date."};
        }
        if (days > 365) {
            return {valid: false, message: "Rental duration cannot exceed 365 days."};
        }
        if (!Number.isInteger(qty) || qty < 1) {
            return {valid: false, message: "Quantity must be a positive whole number."};
        }
        if (qty > Math.max(1, item.quantity || 1000)) {
            return {valid: false, message: `Requested quantity exceeds total listed fleet (${item.quantity}).`};
        }
        return {valid: true, start, end, qty, days};
    }

    function showAvailState(kind, headline, detail = "", retry = false) {
        availBox.className = "avail-box " + kind;
        const nodes = [make("strong", headline)];
        if (detail) nodes.push(make("span", detail));
        if (retry) nodes.push(actionButton("Retry availability check", () => runAvailabilityCheck(), "secondary"));
        availBox.replaceChildren(...nodes);
    }

    function renderQuote(quote) {
        document.querySelector("#qt-days").textContent = String(quote.rentalDays);
        document.querySelector("#qt-qty").textContent = String(quote.quantity);
        document.querySelector("#qt-rate").textContent = formatInr(quote.dailyRate) + " / day";
        document.querySelector("#qt-subtotal").textContent = formatInr(quote.rentalSubtotal);
        document.querySelector("#qt-deposit").textContent = formatInr(quote.refundableDeposit);
        document.querySelector("#qt-total").textContent = formatInr(quote.totalEstimatedAmount);
        quoteCard.hidden = false;
    }

    async function runAvailabilityCheck({preserveOutcome = false} = {}) {
        const check = validateInputs();
        durationEl.textContent = check.days > 0
            ? `${check.days} ${check.days === 1 ? "rental day" : "rental days"}`
            : "Select valid dates";

        if (activeController) {
            activeController.abort();
            activeController = null;
        }

        currentAvailability = null;
        if (!preserveOutcome) outcomeBox.hidden = true;

        if (!check.valid) {
            quoteCard.hidden = true;
            showAvailState("error", "Invalid rental selection", check.message);
            updateActionButtons();
            return;
        }

        const rev = ++checkSequence;
        activeController = new AbortController();
        const {signal} = activeController;
        showAvailState("loading", "Checking live date availability…", "Querying healthy physical fleet and confirmed schedule.");
        updateActionButtons();

        const qs = new URLSearchParams({
            startDate: check.start,
            endDate: check.end,
            quantity: String(check.qty)
        }).toString();

        try {
            const [avail, quote] = await Promise.all([
                api(`/api/v1/equipment/${encodeURIComponent(item.id)}/availability?${qs}`, "GET", undefined, {signal}),
                api(`/api/v1/equipment/${encodeURIComponent(item.id)}/quote?${qs}`, "GET", undefined, {signal})
            ]);
            if (rev !== checkSequence) return;

            currentAvailability = avail;
            tzChip.textContent = avail.timezone || "Asia/Kolkata";
            renderQuote(quote);

            if (avail.fulfillable) {
                showAvailState(
                    "ok",
                    `Available · ${avail.availableQuantity} of ${avail.workingCapacity} healthy units open`,
                    `Request stays PENDING until verified owner approval (${avail.rentalDays} days).`
                );
            } else {
                showAvailState(
                    "warn",
                    `Insufficient capacity · ${avail.availableQuantity} available (${check.qty} requested)`,
                    "Join the strict FIFO waitlist below to get notified if a reservation cancels or equipment returns from maintenance. Notification does not guarantee a hold."
                );
            }
            updateActionButtons();
        } catch (error) {
            if (error.name === "AbortError") return;
            if (rev !== checkSequence) return;
            quoteCard.hidden = true;
            showAvailState("error", "Availability check failed", error.message, true);
            updateActionButtons();
        }
    }

    const scheduleCheck = debounce(() => runAvailabilityCheck(), 220);

    startInput.addEventListener("change", () => {
        if (startInput.value) {
            const nextMin = addDays(startInput.value, 1);
            endInput.min = nextMin;
            if (!endInput.value || endInput.value <= startInput.value) {
                endInput.value = nextMin;
            }
        }
        scheduleCheck();
    });
    endInput.addEventListener("change", scheduleCheck);
    qtyInput.addEventListener("input", scheduleCheck);

    form.addEventListener("submit", async event => {
        event.preventDefault();
        if (submitting || !currentAvailability?.fulfillable) return;
        const check = validateInputs();
        if (!check.valid) return;

        submitting = true;
        submitBtn.disabled = true;
        submitBtn.textContent = "Submitting request…";
        outcomeBox.hidden = true;

        try {
            const created = await api(BOOKINGS_API, "POST", {
                equipmentId: item.id,
                startDate: check.start,
                endDate: check.end,
                requestedQuantity: check.qty,
                purposeNotes: notesInput.value.trim() || null
            });

            outcomeBox.className = "booking-result";
            const head = make("div", null, "booking-top");
            const refTag = make("span", created.bookingReference, "booking-ref");
            head.append(statusPill(created.status), refTag);

            outcomeBox.replaceChildren(
                head,
                make("strong", "Booking request submitted (PENDING owner approval)."),
                make("p", `Estimated total locked at ${formatInr(created.totalEstimatedAmount)} for ${created.rentalDays} days. This reservation is NOT confirmed until the owner approves it.`),
                link("Open My Bookings →", "/my-bookings.html", "secondary")
            );
            outcomeBox.hidden = false;
            showToast(`Booking ${created.bookingReference} submitted (PENDING approval).`);
        } catch (error) {
            if (error.status === 401) {
                location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
                return;
            }
            outcomeBox.className = "booking-result error";
            outcomeBox.replaceChildren(
                make("strong", error.status === 409 ? "Booking conflict" : "Could not submit booking"),
                make("p", error.message)
            );
            outcomeBox.hidden = false;
            showToast(error.message, "error");
            await runAvailabilityCheck({preserveOutcome: true});
        } finally {
            submitting = false;
            submitBtn.textContent = "Request Booking";
            updateActionButtons();
        }
    });

    waitlistBtn.addEventListener("click", async () => {
        if (submitting) return;
        const check = validateInputs();
        if (!check.valid) return;

        submitting = true;
        waitlistBtn.disabled = true;
        waitlistBtn.textContent = "Joining waitlist…";
        outcomeBox.hidden = true;

        try {
            const entry = await api(WAITLIST_API, "POST", {
                equipmentId: item.id,
                startDate: check.start,
                endDate: check.end,
                requestedQuantity: check.qty
            });

            outcomeBox.className = "booking-result";
            const head = make("div", null, "booking-top");
            head.append(statusPill(entry.status), make("span", `FIFO position #${entry.queuePosition ?? 1}`, "booking-ref"));

            outcomeBox.replaceChildren(
                head,
                make("strong", "Added to FIFO waitlist queue."),
                make("p", "You will receive an in-app notification if capacity opens for these dates. Notification offers a booking window and does not hold inventory."),
                link("Open My Waitlist →", "/my-waitlist.html", "secondary")
            );
            outcomeBox.hidden = false;
            showToast(`Joined waitlist at FIFO position #${entry.queuePosition ?? 1}.`);
        } catch (error) {
            if (error.status === 401) {
                location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
                return;
            }
            outcomeBox.className = "booking-result error";
            outcomeBox.replaceChildren(
                make("strong", error.status === 409 ? "Already in queue or booked" : "Could not join waitlist"),
                make("p", error.message)
            );
            outcomeBox.hidden = false;
            showToast(error.message, "error");
        } finally {
            submitting = false;
            waitlistBtn.textContent = "Join Waitlist";
            updateActionButtons();
        }
    });

    await loadViewerRole();
    await runAvailabilityCheck();
}
