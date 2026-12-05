import {api, ME, HISTORY, QUEUE} from "./api.js";
import {BOOKINGS_API, WAITLIST_API, initStudentNotificationBell, link, make} from "./booking-shared.js";
import {bindForm, message} from "./forms.js";

const $ = selector => document.querySelector(selector);
const page = document.body.dataset.workspace;
const roles = {STUDENT: "Student", OWNER: "Equipment owner", CLUB_ADMIN: "Club admin", PLATFORM_ADMIN: "Platform admin"};
const statuses = {PENDING: "Pending", VERIFIED: "Approved", REJECTED: "Rejected"};
const tools = {
    STUDENT: [
        {title: "Smart Project Builder", href: "/project-builder.html", badge: "Live"},
        {title: "DSA Budget Optimizer", href: "/budget-optimizer.html", badge: "Live"},
        {title: "Hardware Compatibility Checker", href: "/compatibility-checker.html", badge: "Live"}
    ],
    OWNER: [
        {title: "Equipment & Asset Tracking", href: "/asset-tracking.html", badge: "Live"},
        {title: "Rental Analytics & Forecasting", href: "/analytics.html", badge: "Live"}
    ],
    CLUB_ADMIN: [
        {title: "Equipment & Asset Tracking", href: "/asset-tracking.html", badge: "Live"},
        {title: "Rental Analytics & Forecasting", href: "/analytics.html", badge: "Live"}
    ]
};
const isApplicant = role => role === "OWNER" || role === "CLUB_ADMIN";
const node = (tag, text, className) => {
    const element = document.createElement(tag);
    if (text != null) element.textContent = text;
    if (className) element.className = className;
    return element;
};

function showAccount(profile) {
    $("#role-label").textContent = roles[profile.role] + " workspace";
    $("#verification-link").hidden = !isApplicant(profile.role);
    $("#logout").hidden = false;
    const list = $("#summary");
    if (!list) return;
    const facts = [
        ["Name", profile.fullName], ["Email", profile.email], ["Role", roles[profile.role]],
        ["Account", profile.accountStatus.toLowerCase()], ["Verification", statuses[profile.verificationStatus]]
    ];
    if (profile.institutionName) facts.push(["Institution", profile.institutionName]);
    list.replaceChildren(...facts.map(([label, value]) => {
        const row = node("div", null, "fact");
        row.append(node("dt", label), node("dd", value));
        return row;
    }));
}

function showProfile(profile) {
    const form = $("#profile-form");
    for (const key of ["fullName", "institutionName", "phoneNumber", "bio"]) {
        form.elements[key].value = profile[key] || "";
    }
    bindForm(form, async values => {
        const fullName = values.fullName.trim();
        const phoneNumber = values.phoneNumber.trim();
        if (fullName.length < 2) throw new Error("Enter at least two characters for your name.");
        if (phoneNumber && !/^[0-9+()\s-]{7,20}$/.test(phoneNumber)) throw new Error("Use 7–20 digits or phone symbols.");
        const updated = await api(ME, "PUT", {fullName, phoneNumber, institutionName: values.institutionName.trim(), bio: values.bio.trim()});
        showAccount(updated);
        for (const key of ["fullName", "institutionName", "phoneNumber", "bio"]) form.elements[key].value = updated[key] || "";
        message("Profile saved.");
    });
}

function requestCard(item, admin = false) {
    const article = node("article", null, "entry");
    article.append(node("h3", item.organizationName), node("p", statuses[item.status], "request-status"));
    if (admin) article.append(node("p", item.applicantName + " · " + roles[item.requestedRole]), node("p", item.applicantEmail));
    article.append(node("p", item.justificationNotes));
    if (item.documentReference) article.append(node("p", "Document reference · " + item.documentReference));
    if (item.adminRemarks) article.append(node("p", "Review notes · " + item.adminRemarks));
    const date = new Date(item.submittedAt);
    const time = node("time", "Submitted " + date.toLocaleDateString(undefined, {dateStyle: "medium"}));
    time.dateTime = item.submittedAt;
    article.append(time);
    return article;
}

async function verification(profile) {
    if (!isApplicant(profile.role)) {
        location.replace("/dashboard.html");
        return;
    }
    async function render(latest) {
        const history = await api(HISTORY);
        const approved = latest.verificationStatus === "VERIFIED";
        const pending = history.some(request => request.status === "PENDING");
        $("#verification-state").textContent = approved ? "Approved" : pending ? "Pending review" :
            latest.verificationStatus === "REJECTED" ? "Rejected" : "Awaiting submission";
        $("#guidance").textContent = approved ? "Your account has been verified." : pending ?
            "A platform administrator will review your request." : "Send your affiliation and supporting details for review.";
        $("#apply").hidden = approved || pending;
        $("#history").replaceChildren(...(history.length ? history.map(item => requestCard(item)) : [node("p", "No requests submitted yet.")]));
    }
    await render(profile);
    const form = $("#verification-form");
    form.elements.organizationName.value = profile.institutionName || "";
    bindForm(form, async values => {
        const organizationName = values.organizationName.trim();
        const justificationNotes = values.justificationNotes.trim();
        if (organizationName.length < 2 || justificationNotes.length < 10) throw new Error("Enter an organization name and at least 10 characters explaining your affiliation.");
        await api(HISTORY, "POST", {organizationName, justificationNotes, documentReference: values.documentReference.trim()});
        $("#apply").hidden = true;
        message("Request submitted.");
        try {
            await render(await api(ME));
        } catch (error) {
            $("#retry").hidden = false;
            message("Request submitted. Refresh to load your updated history. " + error.message, true);
        }
    });
}

let queueVersion = 0;
const queueMessage = (text, error = false) => message(text, error, $("#queue-notice"));

async function explainQueueForbidden(error) {
    if (error && error.status === 403) {
        const current = await api(ME).catch(() => null);
        if (current && current.role !== "PLATFORM_ADMIN") {
            const roleLabel = roles[current.role] || current.role;
            return `Session switched in another browser tab to ${current.email} (${roleLabel}). Browser tabs share cookies—sign back in as Platform Admin or open a separate Incognito/private window for admin review.`;
        }
    }
    return error?.message || "Access denied: you do not have permission for this resource.";
}

function decisionForm(item) {
    const form = node("form");
    const label = node("label", "Review notes (required for rejection)", "field");
    const remarks = node("textarea");
    remarks.name = "remarks";
    remarks.maxLength = 500;
    label.append(remarks);
    const actions = node("div", null, "actions");
    for (const action of ["approve", "reject"]) {
        const button = node("button", action === "approve" ? "Approve request" : "Reject request", action === "approve" ? "primary" : "secondary");
        button.type = "submit";
        button.value = action;
        actions.append(button);
    }
    form.append(label, actions);
    bindForm(form, async (values, button) => {
        const reason = values.remarks.trim();
        if (button.value === "reject" && !reason) throw new Error("Enter a rejection reason for the applicant.");
        try {
            await api(QUEUE + "/" + item.id + "/" + button.value, "POST", {remarks: reason});
        } catch (error) {
            throw new Error(await explainQueueForbidden(error));
        }
        await loadQueue(button.value === "reject" ? "Request rejected." : "Request approved.");
    }, queueMessage);
    return form;
}

async function loadQueue(success = "") {
    const version = ++queueVersion;
    const filter = $("#filter").value;
    $("#queue").replaceChildren();
    queueMessage("Loading verification requests…");
    try {
        const items = await api(QUEUE + (filter ? "?status=" + encodeURIComponent(filter) : ""));
        if (version !== queueVersion) return;
        for (const item of items) {
            const card = requestCard(item, true);
            if (item.status === "PENDING") card.append(decisionForm(item));
            $("#queue").append(card);
        }
        queueMessage([success, items.length ? "" : "No verification requests in this view."].filter(Boolean).join(" "));
    } catch (error) {
        if (version === queueVersion) {
            const msg = await explainQueueForbidden(error);
            if (version === queueVersion) queueMessage([success, msg].filter(Boolean).join(" "), true);
        }
    }
}

async function dashboard(data) {
    const profile = data.profile;
    $("#title").textContent = roles[profile.role] + " dashboard";
    $("#welcome").textContent = "Welcome, " + profile.fullName;
    $("#dashboard-guidance").textContent = isApplicant(profile.role) && !data.privilegedFeaturesEnabled ?
        "Check your verification page for submission details and review updates." : data.verificationGuidance;
    $("#verify-action").hidden = !isApplicant(profile.role);
    if (profile.role === "STUDENT") {
        await initStudentNotificationBell();
        const hub = $("#student-hub");
        const grid = $("#student-nav-cards");
        if (hub && grid) {
            hub.hidden = false;
            const [allBk, pendingBk, confirmedBk, allWl, notifs, wish] = await Promise.all([
                api(BOOKINGS_API + "?size=1").catch(() => ({totalElements: 0})),
                api(BOOKINGS_API + "?status=PENDING&size=1").catch(() => ({totalElements: 0})),
                api(BOOKINGS_API + "?status=CONFIRMED&size=1").catch(() => ({totalElements: 0})),
                api(WAITLIST_API + "?size=1").catch(() => ({totalElements: 0})),
                api(WAITLIST_API + "/notifications").catch(() => []),
                api("/api/v1/wishlist").catch(() => [])
            ]);
            const cards = [
                ["Browse Equipment", "Search campus robotics kits, sensors, and lab hardware.", "Live catalog", "/marketplace.html", "Browse catalog"],
                ["Smart Project Builder", "Generate BOMs, match campus listings, compare rent-vs-buy, and save builds.",
                    "Templates + Custom BOM", "/project-builder.html", "Open Project Builder"],
                ["DSA Budget Optimizer", "Compare exact 0-1 Knapsack DP and Greedy optimization on live availability.",
                    "DP vs Greedy DSA", "/budget-optimizer.html", "Open Optimizer"],
                ["Compatibility Checker", "Audit voltage rails, 3.3V/5V logic, GPIO pins, I2C/SPI buses & motor drivers.",
                    "Rule-Based COA Engine", "/compatibility-checker.html", "Check Compatibility"],
                ["My Bookings", "Track pending approvals, confirmed slots, and cancellations.",
                    `${allBk.totalElements || 0} total · ${pendingBk.totalElements || 0} pending · ${confirmedBk.totalElements || 0} confirmed`,
                    "/my-bookings.html", "Open My Bookings"],
                ["My Waitlist", "View live FIFO queue positions and convert open slots.",
                    `${allWl.totalElements || 0} waitlist entries`, "/my-waitlist.html", "Open My Waitlist"],
                ["Notifications", "Check open waitlist opportunities and booking updates.",
                    `${Array.isArray(notifs) ? notifs.length : 0} open alerts`, "/notifications.html", "Open Notifications"],
                ["Wishlist", "Revisit equipment saved for upcoming lab projects.",
                    `${Array.isArray(wish) ? wish.length : 0} saved listings`, "/wishlist.html", "Open Wishlist"],
                ["Profile", "Update your academic institution and contact details.",
                    profile.institutionName || "Account verified", "/profile.html", "Manage Profile"]
            ];
            grid.replaceChildren(...cards.map(([titleText, desc, stat, href, ctaLabel]) => {
                const card = make("article", null, "student-card");
                const top = make("div");
                top.append(make("p", stat, "card-stat"), make("h3", titleText), make("p", desc, "metadata"));
                card.append(top, link(ctaLabel, href, "secondary"));
                return card;
            }));
        }
    }
    if (profile.role === "PLATFORM_ADMIN") {
        $("#tools").hidden = true;
        $("#review").hidden = false;
        $("#filter").addEventListener("change", () => loadQueue());
        $("#refresh-queue").addEventListener("click", () => loadQueue());
        await loadQueue();
        return;
    }
    if (isApplicant(profile.role) && data.privilegedFeaturesEnabled) {
        for (const navItem of document.querySelectorAll(".custodian-nav")) {
            navItem.hidden = false;
        }
        $("#owner-inventory").hidden = false;
        try {
            const [listings, invSummary, maintSummary, bkSummary, wlSummary, conflictReport] = await Promise.all([
                api("/api/v1/owner/equipment"),
                api("/api/v1/owner/inventory/summary"),
                api("/api/v1/owner/maintenance/summary"),
                api("/api/v1/owner/bookings/summary"),
                api("/api/v1/owner/waitlist/summary"),
                api("/api/v1/owner/bookings/conflict-report")
            ]);
            const active = listings.filter(item => item.status === "ACTIVE").length;
            const quantity = listings.reduce((sum, item) => sum + item.quantity, 0);
            $("#inventory-summary").textContent = active + " active · " + (listings.length - active)
                + " inactive · " + quantity + " total units · "
                + invSummary.lowStockListingsCount + " low stock";
            const brief = $("#maintenance-brief");
            if (brief) {
                const openTotal = maintSummary.openCount + maintSummary.inProgressCount;
                const spend = new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR"})
                    .format(maintSummary.totalMaintenanceCost || 0);
                brief.textContent = openTotal + " active maintenance · " + spend + " total spend";
            }
            const bkBrief = $("#booking-brief");
            if (bkBrief) {
                const conflicts = (conflictReport.confirmedShortfallCount || 0) + (conflictReport.pendingBlockedCount || 0);
                const wlActive = (wlSummary.waitingCount || 0) + (wlSummary.notifiedCount || 0);
                bkBrief.textContent =
                    `${bkSummary.pendingCount || 0} pending requests · ${bkSummary.confirmedCount || 0} confirmed · ` +
                    `${conflicts} conflicts · ${wlActive} waitlist active`;
            }
        } catch (error) {
            $("#inventory-summary").textContent = error.message;
        }
    }
    const roleTools = tools[profile.role] || [];
    if (!roleTools.length || (isApplicant(profile.role) && !data.privilegedFeaturesEnabled)) {
        $("#tools").hidden = true;
    } else {
        $("#future").replaceChildren(...roleTools.map(tool => {
            const item = node("li");
            const actionLink = link(tool.title, tool.href, "action");
            item.append(actionLink, node("span", tool.badge, "tag live"));
            return item;
        }));
    }
}

for (const link of document.querySelectorAll("nav a")) {
    if (link.pathname === location.pathname) link.setAttribute("aria-current", "page");
}
$("#retry").addEventListener("click", () => location.reload());
$("#logout").addEventListener("click", async event => {
    const button = event.currentTarget;
    button.disabled = true;
    button.textContent = "Signing out…";
    try {
        await api("/api/v1/auth/logout", "POST");
        location.replace("/login.html?signed-out");
    } catch (error) {
        button.disabled = false;
        button.textContent = "Sign out";
        message(error.message, true);
    }
});
window.addEventListener("pageshow", event => {
    if (event.persisted) location.reload();
});

async function init() {
    try {
        if (page === "dashboard") {
            const summary = await api(ME + "/dashboard");
            showAccount(summary.profile);
            await dashboard(summary);
        } else {
            const profile = await api(ME);
            showAccount(profile);
            if (page === "profile") showProfile(profile);
            else await verification(profile);
        }
        $("#view").hidden = false;
    } catch (error) {
        message(error.message, true);
        $("#retry").hidden = false;
    } finally {
        $("#loading").hidden = true;
    }
}
init();
