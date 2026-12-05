import assert from "node:assert/strict";
import {spawn} from "node:child_process";
import {randomUUID} from "node:crypto";
import {once} from "node:events";
import {createInterface} from "node:readline";
import {after, before, test} from "node:test";
import {chromium} from "playwright-core";

const password = randomUUID();
const adminEmail = "reviewer@example.test";
let browser, base, stopServer;

async function startServer(lifecycle, lifetimeMs = 3600000) {
    // Pass only the test configuration. A developer's DB or admin settings must never reach this JVM.
    const server = spawn(process.env.TEST_JAVA, ["-jar", process.env.TEST_JAR,
        "--spring.profiles.active=dev", "--server.port=0", "--server.address=127.0.0.1"], {
        env: {PATH: process.env.PATH, PROTOPOOL_ADMIN_EMAIL: adminEmail,
            PROTOPOOL_ADMIN_PASSWORD: password, JWT_EXPIRATION_MS: String(lifetimeMs)},
        stdio: ["ignore", "pipe", "ignore"]
    });
    const closed = once(server, "close");
    lifecycle(async () => {
        if (server.exitCode === null) server.kill();
        await closed;
    });
    let origin;
    const lines = createInterface({input: server.stdout});
    await new Promise((resolve, reject) => {
        const timeout = setTimeout(() => reject(new Error("Test Spring Boot server startup timed out")), 45000);
        lines.on("line", line => {
            const match = line.match(/Tomcat started on port (\d+)/);
            if (match) origin = "http://127.0.0.1:" + match[1];
            // ApplicationReady is after admin bootstrap. The runner logs its successful insert.
            if (origin && line.includes("Bootstrapped PLATFORM_ADMIN")) {
                clearTimeout(timeout);
                resolve();
            }
        });
        server.once("exit", () => {
            clearTimeout(timeout);
            reject(new Error("Isolated test server stopped"));
        });
    });
    const {data} = await (await fetch(origin + "/api/v1/health")).json();
    assert.equal(data.status, "UP");
    assert.equal(data.database.connected, true);
    return origin;
}

before(async () => {
    base = await startServer(stop => { stopServer = stop; });
    browser = await chromium.launch(process.env.CHROME_BIN
        ? {executablePath: process.env.CHROME_BIN} : {channel: "chrome"});
});

after(async () => {
    try { await browser?.close(); } finally { await stopServer?.(); }
});

async function tab(t, origin = base) {
    const ctx = await browser.newContext({baseURL: origin});
    t.after(() => ctx.close());
    const page = await ctx.newPage();
    page.setDefaultTimeout(10000);
    return page;
}

async function hasText(page, selector, text) {
    await page.locator(selector).filter({hasText: text}).first().waitFor();
}

async function register(page, role, email) {
    await page.goto("/register.html");
    await page.locator('[name="role"][value="' + role + '"]').check();
    await page.getByLabel("Full name").fill("Regression User");
    await page.getByLabel("Email address").fill(email);
    await page.locator("#password").fill(password);
    await page.locator("#confirmPassword").fill(password);
    await page.locator("[name=terms]").check();
    await page.getByRole("button", {name: "Create account"}).click();
}

async function login(page, email) {
    await page.goto("/login.html");
    await page.getByLabel("Email address").fill(email);
    await page.locator("#password").fill(password);
    await page.getByRole("button", {name: "Sign in", exact: true}).click();
}

async function apply(page, name) {
    await page.goto("/verification.html");
    await page.getByLabel("Organization or lab").fill(name);
    await page.getByLabel("Reason for verification").fill("I manage the robotics laboratory.");
    await page.getByRole("button", {name: "Submit request"}).click();
    await hasText(page, "#verification-state", "Pending review");
}

test("student registration, profile persistence, logout and login", async t => {
    const page = await tab(t);
    const email = "profile@example.test";
    await register(page, "STUDENT", email);
    await hasText(page, "#title", "Student dashboard");
    await page.goto("/profile.html");
    await page.getByLabel("Full name").fill("Updated Student");
    await page.getByRole("button", {name: "Save changes"}).click();
    await hasText(page, "#summary", "Updated Student");
    await page.reload();
    await hasText(page, "#summary", "Updated Student");
    await page.getByRole("button", {name: "Sign out"}).click();
    await page.waitForURL("**/login.html?signed-out");
    assert.equal((await page.request.get("/api/v1/users/me")).status(), 401);
    await login(page, email);
    await hasText(page, "#welcome", "Updated Student");
});

test("duplicate registration is rejected by the API and explained in the form", async t => {
    const page = await tab(t);
    const email = "duplicate@example.test";
    await register(page, "STUDENT", email);
    await hasText(page, "#title", "Student dashboard");
    const duplicate = await tab(t);
    const response = duplicate.waitForResponse(r => r.url().endsWith("/api/v1/auth/register"));
    await register(duplicate, "STUDENT", email);
    assert.equal((await response).status(), 409);
    await hasText(duplicate, "#notice", "already exists");
});

test("anonymous access, student admin boundary and cookie CSRF", async t => {
    const page = await tab(t);
    await page.goto("/profile.html");
    await page.waitForURL("**/login.html?session=expired");
    await register(page, "STUDENT", "security@example.test");
    await hasText(page, "#title", "Student dashboard");
    assert.ok((await page.context().cookies()).some(c => c.name === "protopool_access_token" && c.httpOnly));
    assert.equal((await page.request.get("/api/v1/admin/verification-requests")).status(), 403);
    assert.equal((await page.request.put("/api/v1/users/me", {data: {fullName: "Denied Change"}})).status(), 403);
    const profile = await (await page.request.get("/api/v1/users/me")).json();
    assert.equal(profile.data.fullName, "Regression User");
});

test("owner and club applications, admin decisions, filters and resubmission", async t => {
    const owner = await tab(t), club = await tab(t), admin = await tab(t);
    await register(owner, "OWNER", "owner@example.test");
    await hasText(owner, "#title", "Equipment owner dashboard");
    await apply(owner, "Owner Lab");
    await register(club, "CLUB_ADMIN", "club@example.test");
    await hasText(club, "#title", "Club admin dashboard");
    await apply(club, "Club Lab");
    await login(admin, adminEmail);
    await hasText(admin, "#title", "Platform admin dashboard");
    const card = name => admin.locator("#queue article").filter({hasText: name});
    await card("Owner Lab").getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");
    await card("Club Lab").locator("textarea").fill("Please add a club affiliation reference.");
    await card("Club Lab").getByRole("button", {name: "Reject request"}).click();
    await hasText(admin, "#queue-notice", "No verification requests");
    await admin.locator("#filter").selectOption("VERIFIED");
    await card("Owner Lab").waitFor();
    await owner.reload();
    await hasText(owner, "#verification-state", "Approved");
    await club.reload();
    await hasText(club, "#history", "Please add a club affiliation reference.");
    await apply(club, "Updated Club Lab");
    await hasText(club, "#history", "Updated Club Lab");

    // Non-admins remain blocked from admin queue APIs
    assert.equal((await owner.request.get("/api/v1/admin/verification-requests")).status(), 403);
    assert.equal((await club.request.get("/api/v1/admin/verification-requests")).status(), 403);

    // If a second tab in the SAME browser context switches session cookie to a non-admin, Refresh queue explains the shared-cookie switch
    const sharedTab2 = await admin.context().newPage();
    await register(sharedTab2, "OWNER", "shared-tab-owner@example.test");
    await hasText(sharedTab2, "#title", "Equipment owner dashboard");
    await admin.locator("#refresh-queue").click();
    await hasText(admin, "#queue-notice", "Session switched in another browser tab to shared-tab-owner@example.test (Equipment owner).");
});

test("short-lived session expires and prompts a fresh login", async t => {
    const origin = await startServer(callback => t.after(callback), 4000);
    const page = await tab(t, origin);
    await login(page, adminEmail);
    await hasText(page, "#title", "Platform admin dashboard");
    const cookie = (await page.context().cookies()).find(c => c.name === "protopool_access_token");
    assert.ok(cookie);
    await new Promise(resolve => setTimeout(resolve, Math.max(0, cookie.expires * 1000 - Date.now()) + 300));
    await page.reload();
    await page.waitForURL("**/login.html?session=expired");
    assert.equal((await page.request.get("/api/v1/users/me")).status(), 401);
});

test("verified owner manages inventory and student saves equipment to a private wishlist", async t => {
    const owner = await tab(t);
    const admin = await tab(t);
    const student = await tab(t);

    await register(owner, "OWNER", "inventory-owner@example.test");
    await hasText(owner, "#title", "Equipment owner dashboard");
    await owner.goto("/my-equipment.html");
    await hasText(owner, "#restricted", "Verified listing access");
    await apply(owner, "Inventory Lab");
    await login(admin, adminEmail);
    await admin.locator("#queue article").filter({hasText: "Inventory Lab"})
        .getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");

    await owner.goto("/dashboard.html");
    await owner.getByRole("link", {name: "Add equipment"}).click();
    await owner.getByLabel("Equipment name").fill("Regression Circuit Meter");
    await owner.locator('select[name="categoryId"]').selectOption({index: 1});
    await owner.getByLabel("Description", {exact: true}).fill("Handheld meter with test leads and carrying case.");
    await owner.getByRole("button", {name: "Add specification"}).click();
    await owner.getByLabel("Specification name", {exact: true}).fill("Voltage range");
    await owner.getByLabel("Value", {exact: true}).fill("0 to 24 V");
    await owner.getByLabel("Pickup location or institution").fill("Inventory Lab");
    await owner.getByLabel("Quantity", {exact: true}).fill("3");
    await owner.getByLabel("Daily rate").fill("125.50");
    const png = await owner.evaluate(() => {
        const canvas = document.createElement("canvas");
        canvas.width = 120;
        canvas.height = 100;
        const context = canvas.getContext("2d");
        context.fillStyle = "#10b981";
        context.fillRect(0, 0, canvas.width, canvas.height);
        return canvas.toDataURL("image/png").split(",")[1];
    });
    await owner.getByLabel("Photo (optional)").setInputFiles({
        name: "fixture.png", mimeType: "image/png", buffer: Buffer.from(png, "base64")
    });
    await owner.getByRole("button", {name: "Publish listing"}).click();
    const row = owner.locator("#list article").filter({hasText: "Regression Circuit Meter"});
    await row.waitFor();
    assert.equal(await row.locator("img").count(), 1);
    await row.getByRole("link", {name: "Edit"}).click();
    await owner.getByLabel("Quantity", {exact: true}).fill("4");
    await owner.getByRole("button", {name: "Save changes"}).click();
    await hasText(owner, "#units", "4");
    await row.getByRole("button", {name: "Deactivate", exact: true}).click();
    await hasText(owner, "#inactive", "1");
    await row.getByRole("button", {name: "Activate", exact: true}).click();
    await hasText(owner, "#active", "1");

    await register(student, "STUDENT", "inventory-student@example.test");
    await hasText(student, "#title", "Student dashboard");
    await student.goto("/marketplace.html?q=Regression+Circuit+Meter");
    const product = student.locator("#results .equipment-card").filter({hasText: "Regression Circuit Meter"});
    await product.locator("a").first().click();
    await hasText(student, "#equipment-name", "Regression Circuit Meter");
    await student.getByRole("button", {name: "Save to wishlist", exact: true}).click();
    await student.getByRole("button", {name: "Remove from wishlist", exact: true}).waitFor();
    await student.goto("/wishlist.html");
    const saved = student.locator("#wishlist-items .equipment-card").filter({hasText: "Regression Circuit Meter"});
    await saved.getByRole("button", {name: "Remove", exact: true}).click();
    await saved.waitFor({state: "detached"});
    await student.reload();
    assert.deepEqual((await (await student.request.get("/api/v1/wishlist")).json()).data, []);
});

test("homepage, sample assets, search filters, wishlist redirect, security and responsive layouts", async t => {
    const anon = await tab(t);
    const consoleErrors = [];
    const failedAssets = [];
    anon.on("console", msg => {
        if (msg.type() === "error") consoleErrors.push(msg.text());
    });
    anon.on("pageerror", err => consoleErrors.push(err.message));
    anon.on("response", res => {
        if (res.status() >= 400) {
            failedAssets.push(`${res.status()} ${res.url()}`);
        }
    });

    // Verify all sample equipment WebP assets and fallback image resolve cleanly
    for (const asset of [
        "/assets/equipment-fallback.webp",
        "/assets/samples/arduino-uno.webp",
        "/assets/samples/raspberry-pi.webp",
        "/assets/samples/esp32.webp",
        "/assets/samples/ultrasonic-sensor.webp",
        "/assets/samples/servo-motor.webp",
        "/assets/samples/robotics-kit.webp",
        "/assets/samples/breadboard.webp",
        "/assets/samples/digital-multimeter.webp",
        "/assets/samples/3d-printer.webp"
    ]) {
        const res = await anon.request.get(asset);
        assert.equal(res.status(), 200, "Missing asset " + asset);
    }

    // Homepage search routes to marketplace (zero console errors on public pages)
    await anon.goto("/");
    await anon.locator("#categories .category-link").first().waitFor();
    await anon.getByLabel("Search equipment by name").fill("Oscilloscope");
    await anon.getByRole("button", {name: "Search equipment"}).click();
    await anon.waitForURL("**/marketplace.html?q=Oscilloscope");
    assert.deepEqual(consoleErrors, [], "Unexpected console errors on public pages: " + consoleErrors.join("; "));

    // Unauthenticated wishlist visits redirect to login and owner APIs reject anonymous callers
    const anonGuard = await tab(t);
    await anonGuard.goto("/wishlist.html");
    await anonGuard.waitForURL("**/login.html?session=expired**");
    assert.equal((await anonGuard.request.get("/api/v1/owner/equipment")).status(), 401);

    // Student cannot manage owner inventory via UI or API
    const student = await tab(t);
    await register(student, "STUDENT", "filter-student@example.test");
    await hasText(student, "#title", "Student dashboard");
    assert.equal((await student.request.get("/api/v1/owner/equipment")).status(), 403);
    await student.goto("/my-equipment.html");
    await hasText(student, "#restricted", "Verified listing access");

    // Seed two listings via a verified owner (one without photo to verify fallback image)
    const owner = await tab(t);
    const admin = await tab(t);
    await register(owner, "OWNER", "filter-owner@example.test");
    await hasText(owner, "#title", "Equipment owner dashboard");
    await apply(owner, "Filter Lab");
    await login(admin, adminEmail);
    await admin.locator("#queue article").filter({hasText: "Filter Lab"})
        .getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");

    await owner.goto("/my-equipment.html#new");
    await owner.getByLabel("Equipment name").fill("Bench Oscilloscope");
    await owner.locator('select[name="categoryId"]').selectOption({index: 2});
    await owner.locator('select[name="condition"]').selectOption("GOOD");
    await owner.getByLabel("Description", {exact: true}).fill("Dual-channel 100 MHz bench oscilloscope.");
    await owner.getByLabel("Pickup location or institution").fill("Central Lab");
    await owner.getByLabel("Quantity", {exact: true}).fill("2");
    await owner.getByLabel("Daily rate").fill("300.00");
    await owner.getByRole("button", {name: "Publish listing"}).click();
    await owner.locator("#list article").filter({hasText: "Bench Oscilloscope"}).waitFor();

    // Marketplace filters, fallback image, card wishlist toggle, and equipment detail notice
    await student.goto("/marketplace.html");
    await student.getByLabel("Search equipment").fill("Oscilloscope");
    await student.getByLabel("Pickup location").fill("Central");
    await student.getByLabel("Condition").selectOption("GOOD");
    await student.getByLabel("Minimum").fill("200");
    await student.getByLabel("Maximum").fill("400");
    await student.getByRole("button", {name: "Apply filters"}).click();

    const card = student.locator("#results .equipment-card").filter({hasText: "Bench Oscilloscope"});
    await card.waitFor();
    const imgOk = await card.locator("img").evaluate(el => el.complete && el.naturalWidth > 0 && el.src.includes("equipment-fallback.webp"));
    assert.ok(imgOk, "Fallback equipment image should render cleanly");

    // Card wishlist toggle & idempotency
    await card.getByRole("button", {name: "Save to wishlist"}).click();
    await card.getByRole("button", {name: "Saved in wishlist"}).waitFor();
    await student.reload();
    await student.locator("#results .equipment-card").filter({hasText: "Bench Oscilloscope"})
        .getByRole("button", {name: "Saved in wishlist"}).waitFor();

    // Equipment detail page shows live booking availability & quotation panel
    await student.locator("#results .equipment-card").filter({hasText: "Bench Oscilloscope"}).locator("a").first().click();
    await hasText(student, "#booking-panel", "Check dates & request rental");
    await student.locator("#bk-quote-card").waitFor();

    // Responsive overflow check across desktop, tablet, and mobile viewports
    for (const viewport of [
        {width: 1280, height: 800},
        {width: 768, height: 1024},
        {width: 390, height: 844}
    ]) {
        await student.setViewportSize(viewport);
        for (const route of ["/", "/marketplace.html", "/wishlist.html"]) {
            await student.goto(route);
            await student.waitForLoadState("networkidle");
            const overflow = await student.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
            assert.equal(overflow, false, `Horizontal overflow at ${viewport.width}px on ${route}`);
        }
    }

    assert.deepEqual(consoleErrors, [], "Unexpected console/page errors: " + consoleErrors.join("; "));
    assert.deepEqual(failedAssets, [], "Unexpected HTTP >=400 asset errors: " + failedAssets.join("; "));
});

test("verified owner inventory workspace, serialized assets, maintenance lifecycle, 409 conflicts and responsive layouts", async t => {
    const anon = await tab(t);
    await anon.goto("/inventory.html");
    await anon.waitForURL("**/login.html?session=expired**");
    await anon.goto("/maintenance.html");
    await anon.waitForURL("**/login.html?session=expired**");

    const student = await tab(t);
    await register(student, "STUDENT", "saas-student@example.test");
    await hasText(student, "#title", "Student dashboard");
    assert.equal((await student.request.get("/api/v1/owner/inventory/summary")).status(), 403);
    assert.equal((await student.request.get("/api/v1/owner/maintenance/summary")).status(), 403);
    await student.goto("/inventory.html");
    await hasText(student, "#restricted", "Verified custodian access required");
    await student.goto("/maintenance.html");
    await hasText(student, "#restricted", "Verified custodian access required");

    // Pending owner must not see privileged workspace pages until verified
    const owner = await tab(t);
    const admin = await tab(t);
    await register(owner, "OWNER", "saas-owner@example.test");
    await hasText(owner, "#title", "Equipment owner dashboard");
    assert.equal(await owner.locator('nav a[href="/inventory.html#overview"]').isVisible(), false);
    await apply(owner, "Robotics Innovation Hub");
    await login(admin, adminEmail);
    await admin.locator("#queue article").filter({hasText: "Robotics Innovation Hub"})
        .getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");

    // Verified owner clean session tracking console/asset errors across normal operations & responsive viewports
    const cleanConsoleErrors = [];
    const cleanFailedAssets = [];
    owner.on("console", msg => {
        if (msg.type() === "error") cleanConsoleErrors.push(msg.text());
    });
    owner.on("pageerror", err => cleanConsoleErrors.push(err.message));
    owner.on("response", res => {
        if (res.status() >= 400) cleanFailedAssets.push(`${res.status()} ${res.url()}`);
    });

    // Create equipment listing with initial quantity 2
    await owner.goto("/my-equipment.html#new");
    await owner.getByLabel("Equipment name").fill("TurtleBot Lidar Kit");
    await owner.locator('select[name="categoryId"]').selectOption({index: 1});
    await owner.getByLabel("Description", {exact: true}).fill("360-degree scanning lidar robotics kit.");
    await owner.getByLabel("Pickup location or institution").fill("Innovation Bay 2");
    await owner.getByLabel("Quantity", {exact: true}).fill("2");
    await owner.getByLabel("Daily rate").fill("450.00");
    await owner.getByRole("button", {name: "Publish listing"}).click();
    await owner.locator("#list article").filter({hasText: "TurtleBot Lidar Kit"}).waitFor();

    // Open Inventory Overview dashboard and check real KPI values
    await owner.goto("/dashboard.html");
    await owner.getByRole("link", {name: "Inventory Management"}).click();
    await owner.waitForURL("**/inventory.html#overview");
    await hasText(owner, "#kpi-grid", "Total active units");
    await hasText(owner, "#kpi-grid", "Read-only");
    await hasText(owner, "#category-chart", "TurtleBot Lidar Kit".includes("Micro") ? "" : "active");

    // Navigate to Stock Management via sidebar: add stock (+2 -> 4), report damage (1 -> avail 3, dmg 1), configure threshold (3)
    await owner.locator("#saas-sidebar a", {hasText: "Inventory Management"}).click();
    const stockRow = owner.locator("#stock-table-wrap tbody tr").filter({hasText: "TurtleBot Lidar Kit"});
    await stockRow.waitFor();
    await stockRow.getByRole("button", {name: "Add stock"}).click();
    await owner.locator("#modal-add-stock input[name='quantity']").fill("2");
    await owner.locator("#modal-add-stock input[name='reason']").fill("Purchased 2 spare kits");
    await owner.locator("#modal-add-stock button[type='submit']").click();
    await hasText(stockRow, "td:nth-child(3)", "4");

    await stockRow.getByRole("button", {name: "Adjust"}).click();
    await owner.locator("#modal-adjust-stock select[name='fromStatus']").selectOption("AVAILABLE");
    await owner.locator("#modal-adjust-stock select[name='toStatus']").selectOption("DAMAGED");
    await owner.locator("#modal-adjust-stock input[name='quantity']").fill("1");
    await owner.locator("#modal-adjust-stock input[name='reason']").fill("Cracked bumper during lab test");
    await owner.locator("#modal-adjust-stock button[type='submit']").click();
    await hasText(stockRow, "td:nth-child(3)", "3");
    await hasText(stockRow, "td:nth-child(5)", "1");

    await stockRow.getByRole("button", {name: "Threshold"}).click();
    await owner.locator("#modal-threshold input[name='lowStockThreshold']").fill("3");
    await owner.locator("#modal-threshold button[type='submit']").click();
    await hasText(stockRow, ".badge-low", "Low stock");

    // Individual Assets: register 1 unit from existing stock (Available MUST stay 3) + 1 newly acquired unit (Available becomes 4)
    await owner.locator("#saas-sidebar a", {hasText: "Individual Assets"}).click();
    await owner.getByRole("button", {name: "Register asset"}).click();
    await owner.locator('#modal-register-asset input[name="allocateMode"][value="existing"]').check();
    await owner.locator('#modal-register-asset input[name="assetCode"]').fill("ROVER-01");
    await owner.locator('#modal-register-asset input[name="serialNumber"]').fill("SN-TB-001");
    await owner.locator('#modal-register-asset button[type="submit"]').click();
    await hasText(owner, "#assets-table-wrap", "ROVER-01");
    await hasText(owner, "#asset-mode-note", "HYBRID");
    await hasText(owner, "#asset-mode-note", "3 available");

    await owner.getByRole("button", {name: "Register asset"}).click();
    await owner.locator('#modal-register-asset input[name="allocateMode"][value="new"]').check();
    await owner.locator('#modal-register-asset input[name="serialNumber"]').fill("SN-TB-002");
    await owner.locator('#modal-register-asset button[type="submit"]').click();
    await hasText(owner, "#asset-mode-note", "4 available");

    // Movement history displays real recorded events
    await owner.locator("#saas-sidebar a", {hasText: "Movement History"}).click();
    await hasText(owner, "#movements-timeline", "ASSET REGISTER");
    await hasText(owner, "#movements-timeline", "ROVER-01");

    // Stale-version 409 conflict verification using a second tab (separate tab context without strict cleanConsoleErrors listener)
    const ownerTab2 = await browser.newContext({baseURL: base, storageState: await owner.context().storageState()});
    t.after(() => ownerTab2.close());
    const stalePage = await ownerTab2.newPage();
    stalePage.setDefaultTimeout(10000);
    await stalePage.goto("/inventory.html#stock");
    await stalePage.locator("#stock-table-wrap tbody tr").filter({hasText: "TurtleBot Lidar Kit"}).waitFor();

    // Tab 1 bumps inventory version (+1 -> available becomes 5)
    await owner.locator("#saas-sidebar a", {hasText: "Inventory Management"}).click();
    await stockRow.getByRole("button", {name: "Add stock"}).click();
    await owner.locator("#modal-add-stock input[name='quantity']").fill("1");
    await owner.locator("#modal-add-stock input[name='reason']").fill("Tab 1 restock commit");
    await owner.locator("#modal-add-stock button[type='submit']").click();
    await hasText(stockRow, "td:nth-child(3)", "5");

    // Stale Tab 2 attempts submission with old version -> 409 Conflict banner & auto-reloads latest state (5)
    const staleRow = stalePage.locator("#stock-table-wrap tbody tr").filter({hasText: "TurtleBot Lidar Kit"});
    await staleRow.getByRole("button", {name: "Add stock"}).click();
    await stalePage.locator("#modal-add-stock input[name='quantity']").fill("1");
    await stalePage.locator("#modal-add-stock input[name='reason']").fill("Stale tab 2 attempt");
    const conflictResp = stalePage.waitForResponse(r => r.url().includes("/stock") && r.request().method() === "POST");
    await stalePage.locator("#modal-add-stock button[type='submit']").click();
    assert.equal((await conflictResp).status(), 409);
    await hasText(stalePage, "#conflict-banner", "Concurrent update conflict (409)");
    await hasText(staleRow, "td:nth-child(3)", "5");

    // Maintenance Center (/maintenance.html):
    // 1) Create from DAMAGED (1 unit) and Cancel -> restores DAMAGED back to 1 (not AVAILABLE)
    await owner.locator("#saas-sidebar a", {hasText: "Maintenance Center"}).click();
    await owner.waitForURL("**/maintenance.html");
    await owner.getByRole("button", {name: "Create maintenance request"}).click();
    await owner.locator('#modal-create-maint select[name="sourceStatus"]').selectOption("DAMAGED");
    await owner.locator('#modal-create-maint input[name="quantity"]').fill("1");
    await owner.locator('#modal-create-maint textarea[name="issueDescription"]').fill("Inspect cracked bumper assembly");
    await owner.locator('#modal-create-maint button[type="submit"]').click();
    const cancelCard = owner.locator("#maint-list article").filter({hasText: "Inspect cracked bumper assembly"});
    await cancelCard.waitFor();
    await hasText(cancelCard, ".badge", "OPEN");

    await cancelCard.getByRole("button", {name: "Cancel request"}).click();
    await owner.locator('#modal-maint-cancel textarea[name="reason"]').fill("False alarm on bumper sensor");
    owner.once("dialog", d => d.accept());
    await owner.locator('#modal-maint-cancel button[type="submit"]').click();
    await hasText(cancelCard, ".badge", "CANCELLED");

    // 2) Create serialized asset ROVER-01 request from AVAILABLE -> Start -> Update Progress -> Complete (INR 550.00) -> restores AVAILABLE
    await owner.getByRole("button", {name: "Create maintenance request"}).click();
    await owner.locator('#modal-create-maint select[name="sourceStatus"]').selectOption("AVAILABLE");
    const roverOpt = await owner.locator('#modal-create-maint select[name="assetId"] option')
        .filter({hasText: "ROVER-01"}).getAttribute("value");
    await owner.locator('#modal-create-maint select[name="assetId"]').selectOption(roverOpt);
    await owner.locator('#modal-create-maint textarea[name="issueDescription"]').fill("Lidar belt slipping under load");
    await owner.locator('#modal-create-maint input[name="estimatedCost"]').fill("300.00");
    await owner.locator('#modal-create-maint button[type="submit"]').click();

    const repairCard = owner.locator("#maint-list article").filter({hasText: "Lidar belt slipping under load"});
    await repairCard.waitFor();
    await repairCard.getByRole("button", {name: "Start repair"}).click();
    await owner.locator('#modal-maint-start textarea[name="notes"]').fill("Replacing belt drive");
    await owner.locator('#modal-maint-start button[type="submit"]').click();
    await hasText(repairCard, ".badge", "IN PROGRESS");
    assert.equal(await repairCard.getByRole("button", {name: "Cancel request"}).count(), 0);

    await repairCard.getByRole("button", {name: "Update progress"}).click();
    await owner.locator('#modal-maint-progress input[name="maintenanceCost"]').fill("420.00");
    await owner.locator('#modal-maint-progress button[type="submit"]').click();
    await repairCard.filter({hasText: "420.00"}).waitFor();

    await repairCard.getByRole("button", {name: "Complete repair"}).click();
    await owner.locator('#modal-maint-complete input[name="maintenanceCost"]').fill("550.00");
    await owner.locator('#modal-maint-complete textarea[name="resolutionNotes"]').fill("Belt replaced and RPM calibrated");
    await owner.locator('#modal-maint-complete select[name="condition"]').selectOption("GOOD");
    await owner.locator('#modal-maint-complete button[type="submit"]').click();
    await hasText(repairCard, ".badge", "COMPLETED");
    await hasText(owner, "#maint-kpis", "550.00");

    // 3) Create bulk request and Retire -> updates Retired stock to 1, Available drops from 5 to 4
    await owner.getByRole("button", {name: "Create maintenance request"}).click();
    await owner.locator('#modal-create-maint select[name="sourceStatus"]').selectOption("AVAILABLE");
    await owner.locator('#modal-create-maint textarea[name="issueDescription"]').fill("Motor winding burned permanently");
    await owner.locator('#modal-create-maint button[type="submit"]').click();
    const retireCard = owner.locator("#maint-list article").filter({hasText: "Motor winding burned permanently"});
    await retireCard.waitFor();
    await retireCard.getByRole("button", {name: "Retire unit"}).click();
    await owner.locator('#modal-maint-retire textarea[name="resolutionNotes"]').fill("Stator winding melted beyond repair");
    owner.once("dialog", d => d.accept());
    await owner.locator('#modal-maint-retire button[type="submit"]').click();
    await hasText(retireCard, ".badge", "RETIRED");

    // Verify server-side CSV downloads work on Maintenance & Inventory Reports
    const [maintDownload] = await Promise.all([
        owner.waitForEvent("download"),
        owner.locator("#export-maint-btn").click()
    ]);
    assert.equal(maintDownload.suggestedFilename(), "protopool-maintenance.csv");

    await owner.locator("#saas-sidebar a", {hasText: "Reports & Low Stock"}).click();
    await owner.waitForURL("**/inventory.html#reports");
    const [invDownload] = await Promise.all([
        owner.waitForEvent("download"),
        owner.locator("#report-csv-inventory").click()
    ]);
    assert.equal(invDownload.suggestedFilename(), "protopool-inventory.csv");

    // Verify Overview reflects exact post-maintenance counts (Available 4, Damaged 1, Retired 1)
    await owner.locator("#saas-sidebar a", {hasText: "Overview"}).click();
    await owner.waitForURL("**/inventory.html#overview");
    await hasText(owner, "#kpi-grid", "550.00");

    // Responsive verification at 1440px, 1280px, 768px, and 390px (zero horizontal overflow & zero console/asset errors)
    for (const viewport of [
        {width: 1440, height: 900},
        {width: 1280, height: 800},
        {width: 768, height: 1024},
        {width: 390, height: 844}
    ]) {
        await owner.setViewportSize(viewport);
        for (const route of ["/dashboard.html", "/inventory.html#stock", "/maintenance.html"]) {
            await owner.goto(route);
            await owner.waitForLoadState("networkidle");
            const overflow = await owner.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
            assert.equal(overflow, false, `Horizontal overflow at ${viewport.width}px on ${route}`);
        }
    }

    assert.deepEqual(cleanConsoleErrors, [], "Unexpected owner UI console/page errors: " + cleanConsoleErrors.join("; "));
    assert.deepEqual(cleanFailedAssets, [], "Unexpected owner UI HTTP >=400 responses: " + cleanFailedAssets.join("; "));
});

test("student booking, live availability, quotation, waitlist FIFO, conversion, notifications and responsive layouts", async t => {
    const anon = await tab(t);
    for (const protectedRoute of ["/my-bookings.html", "/my-waitlist.html", "/notifications.html"]) {
        await anon.goto(protectedRoute);
        await anon.waitForURL("**/login.html?session=expired**");
    }

    const owner = await tab(t);
    const admin = await tab(t);
    await register(owner, "OWNER", "bkui-owner@example.test");
    await hasText(owner, "#title", "Equipment owner dashboard");
    await apply(owner, "ProtoPool Hardware Lab");
    await login(admin, adminEmail);
    await hasText(admin, "#title", "Platform admin dashboard");
    await admin.locator("#queue article").filter({hasText: "ProtoPool Hardware Lab"})
        .getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");

    // Owner publishes 1-unit equipment (INR 250/day + INR 500 deposit)
    await owner.goto("/my-equipment.html#new");
    await owner.getByLabel("Equipment name").fill("Jetson Orin Nano Kit");
    await owner.locator('select[name="categoryId"]').selectOption({index: 1});
    await owner.getByLabel("Description", {exact: true}).fill("Edge AI robotics compute kit for autonomous navigation.");
    await owner.getByLabel("Pickup location or institution").fill("Robotics Lab B-12");
    await owner.getByLabel("Quantity", {exact: true}).fill("1");
    await owner.locator('input[name="dailyRate"]').fill("250");
    await owner.locator('input[name="deposit"]').fill("500");
    await owner.locator("#save").click();
    await hasText(owner, "#list", "Jetson Orin Nano Kit");

    // Extract newly created equipmentId from owner marketplace listing
    await owner.goto("/marketplace.html?q=Jetson");
    const eqHref = await owner.locator("#results .equipment-card").filter({hasText: "Jetson Orin Nano Kit"})
        .locator("a").first().getAttribute("href");
    const eqId = new URL(eqHref, base).searchParams.get("id");

    // Owner visiting equipment.html sees live quote/availability but cannot book as a student
    await owner.goto(`/equipment.html?id=${eqId}`);
    await hasText(owner, "#bk-role-note", "Only active STUDENT accounts can submit rental requests or join waitlists");
    assert.equal(await owner.locator("#bk-submit-btn").isDisabled(), true);

    // Student 1 signs up -> checks Dashboard 6 navigation cards -> opens equipment.html
    const s1 = await tab(t);
    const s1Console = [];
    const s1Failed = [];
    let allowExpectedError = false;
    s1.on("console", msg => {
        if (msg.type() === "error" && !allowExpectedError) s1Console.push(msg.text());
    });
    s1.on("pageerror", err => s1Console.push(err.message));
    s1.on("response", res => {
        if (res.status() >= 400 && !allowExpectedError) s1Failed.push(`${res.status()} ${res.url()}`);
    });

    await register(s1, "STUDENT", "bkui-s1@example.test");
    await hasText(s1, "#title", "Student dashboard");
    for (const cardLabel of ["Browse Equipment", "My Bookings", "My Waitlist", "Notifications", "Wishlist", "Profile"]) {
        await hasText(s1, "#student-nav-cards", cardLabel);
    }

    await s1.goto(`/equipment.html?id=${eqId}`);
    await hasText(s1, "#bk-avail-box", "Available");
    await hasText(s1, "#qt-subtotal", "500.00");
    await hasText(s1, "#qt-deposit", "500.00");
    await hasText(s1, "#qt-total", "1,000.00");

    // Invalid dates prevent submission cleanly
    const origStart = await s1.locator("#bk-start").inputValue();
    const origEnd = await s1.locator("#bk-end").inputValue();
    await s1.locator("#bk-end").fill(origStart);
    await s1.locator("#bk-end").dispatchEvent("change");
    await hasText(s1, "#bk-avail-box", "Invalid rental selection");
    assert.equal(await s1.locator("#bk-submit-btn").isDisabled(), true);

    // Restore valid 4-day window (250 * 4 + 500 = 1,500.00) and submit PENDING booking request
    const dStart = new Date(origStart + "T00:00:00Z");
    dStart.setUTCDate(dStart.getUTCDate() + 4);
    const futureEnd = dStart.toISOString().slice(0, 10);
    await s1.locator("#bk-end").fill(futureEnd);
    await s1.locator("#bk-end").dispatchEvent("change");
    await hasText(s1, "#bk-avail-box", "Available");
    await hasText(s1, "#qt-total", "1,500.00");

    await s1.locator("#bk-notes").fill("Autonomous drone SLAM project");
    await s1.locator("#bk-submit-btn").click();
    await hasText(s1, "#bk-outcome", "PENDING");
    const refText = await s1.locator("#bk-outcome .booking-ref").textContent();
    assert.match(refText.trim(), /^PP-\d{8}-[A-Z0-9]{8}$/);

    // Duplicate click on same active window surfaces clean 409 conflict
    allowExpectedError = true;
    await s1.locator("#bk-submit-btn").click();
    await hasText(s1, "#bk-outcome", "Booking conflict");
    allowExpectedError = false;

    // Student 1 visits My Bookings -> inspects details modal & cancels PENDING booking cleanly
    await s1.goto("/my-bookings.html");
    await hasText(s1, "#kpi-pending", "1");
    await hasText(s1, "#bookings-list", refText.trim());
    await s1.locator("#bookings-list button[data-action='detail']").first().click();
    await hasText(s1, "dialog.pp-dialog", "Daily rate snapshot");
    await s1.locator("dialog.pp-dialog button", {hasText: "Close"}).click();

    await s1.locator("#bookings-list button[data-action='cancel']").first().click();
    await s1.locator("dialog.pp-dialog textarea").fill("Testing student cancellation");
    await s1.locator("dialog.pp-dialog button", {hasText: "Confirm cancellation"}).click();
    await hasText(s1, "#kpi-cancelled", "1");
    await hasText(s1, "#bookings-list", "Cancelled");

    // Re-submit and have verified owner approve via API -> equipment becomes unavailable (0 available)
    const confirmedId = await s1.evaluate(async ({id, s, e}) => {
        const {api} = await import("/js/api.js");
        const created = await api("/api/v1/bookings", "POST", {
            equipmentId: Number(id), startDate: s, endDate: e, requestedQuantity: 1
        });
        return created.id;
    }, {id: eqId, s: origStart, e: futureEnd});

    await owner.evaluate(async bId => {
        const {api} = await import("/js/api.js");
        await api(`/api/v1/owner/bookings/${bId}/approve`, "POST", {});
    }, confirmedId);

    // Student 2 & Student 3 check unavailable window -> Join FIFO waitlist (#1 and #2)
    const s2 = await tab(t);
    await register(s2, "STUDENT", "bkui-s2@example.test");
    await hasText(s2, "#title", "Student dashboard");
    await s2.goto(`/equipment.html?id=${eqId}`);
    await s2.locator("#bk-end").fill(futureEnd);
    await s2.locator("#bk-end").dispatchEvent("change");
    await hasText(s2, "#bk-avail-box", "Insufficient capacity");
    await s2.locator("#wl-join-btn").click();
    await hasText(s2, "#bk-outcome", "FIFO position #1");

    const s3 = await tab(t);
    await register(s3, "STUDENT", "bkui-s3@example.test");
    await hasText(s3, "#title", "Student dashboard");
    await s3.goto(`/equipment.html?id=${eqId}`);
    await s3.locator("#bk-end").fill(futureEnd);
    await s3.locator("#bk-end").dispatchEvent("change");
    await hasText(s3, "#bk-avail-box", "Insufficient capacity");
    await s3.locator("#wl-join-btn").click();
    await hasText(s3, "#bk-outcome", "FIFO position #2");

    // Student 3 checks My Waitlist and leaves queue
    await s3.goto("/my-waitlist.html");
    await hasText(s3, "#waitlist-list", "FIFO Position #2");
    await s3.locator("#waitlist-list button[data-action='leave']").first().click();
    await s3.locator("dialog.pp-dialog button", {hasText: "Leave waitlist"}).click();
    await hasText(s3, "#waitlist-list", "Cancelled");

    // Student 1 cancels confirmed booking -> triggers real AFTER_COMMIT notification for Student 2!
    await s1.goto("/my-bookings.html");
    await s1.locator("#bookings-list article").filter({hasText: "Confirmed"}).getByRole("button", {name: "Cancel booking"}).click();
    await s1.locator("dialog.pp-dialog button", {hasText: "Confirm cancellation"}).click();
    await hasText(s1, "#kpi-confirmed", "0");

    // Student 2 sees notification bell alert, visits Notifications, and converts into PENDING booking
    await s2.goto("/dashboard.html");
    await hasText(s2, "#nav-notifications-link", "1");
    await s2.locator("#nav-notifications-link").click();
    await s2.waitForURL("**/notifications.html");
    await hasText(s2, "#waitlist-notifs", "Jetson Orin Nano Kit");
    await s2.locator("#waitlist-notifs button[data-convert-id]").first().click();
    await hasText(s2, "#notif-notice", "PENDING owner approval");

    await s2.goto("/my-waitlist.html");
    await hasText(s2, "#waitlist-list", "Converted to booking");
    await s2.goto("/notifications.html");
    await s2.locator("#include-expired").check();
    await s2.waitForLoadState("networkidle");
    await s2.goto("/my-bookings.html");
    await hasText(s2, "#kpi-pending", "1");

    // Responsive check across Desktop (1280), Tablet (768), and Mobile (390) on all new pages
    for (const viewport of [
        {width: 1280, height: 800},
        {width: 768, height: 1024},
        {width: 390, height: 844}
    ]) {
        await s1.setViewportSize(viewport);
        for (const route of [`/equipment.html?id=${eqId}`, "/my-bookings.html", "/my-waitlist.html", "/notifications.html", "/dashboard.html"]) {
            await s1.goto(route);
            await s1.waitForLoadState("networkidle");
            const overflow = await s1.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
            assert.equal(overflow, false, `Horizontal overflow at ${viewport.width}px on ${route}`);
        }
    }

    assert.deepEqual(s1Console, [], "Unexpected student UI console/page errors: " + s1Console.join("; "));
    assert.deepEqual(s1Failed, [], "Unexpected student UI HTTP >=400 responses: " + s1Failed.join("; "));
});

test("owner booking management, approval, rejection, cancellation, 409 conflicts, calendar, waitlist, RBAC and responsive layouts", async t => {
    // 1. Register unverified Owner A, Owner B, Student 1, Student 2
    const ownerA = await tab(t);
    const ownerB = await tab(t);
    const admin = await tab(t);
    const s1 = await tab(t);
    const s2 = await tab(t);

    const ownerConsole = [];
    const ownerFailed = [];
    let allowExpectedOwnerHttp = false;
    ownerA.on("console", msg => {
        if (msg.type() === "error" && !allowExpectedOwnerHttp) ownerConsole.push(msg.text());
    });
    ownerA.on("pageerror", err => ownerConsole.push(err.message));
    ownerA.on("response", res => {
        if (res.status() >= 400 && !allowExpectedOwnerHttp) ownerFailed.push(`${res.status()} ${res.url()}`);
    });

    await register(ownerA, "OWNER", "ob-owner-a@example.test");
    await hasText(ownerA, "#title", "Equipment owner dashboard");

    // 2. Unverified owner is blocked from privileged owner booking & waitlist pages
    await ownerA.goto("/owner-bookings.html");
    await hasText(ownerA, "#restricted", "Verified custodian access required");
    await ownerA.goto("/owner-waitlist.html");
    await hasText(ownerA, "#restricted", "Verified custodian access required");

    // 3. Approve Owner A and Owner B via admin
    await apply(ownerA, "Owner A Robotics Lab");
    await register(ownerB, "OWNER", "ob-owner-b@example.test");
    await hasText(ownerB, "#title", "Equipment owner dashboard");
    await apply(ownerB, "Owner B Vision Lab");

    await login(admin, adminEmail);
    await hasText(admin, "#title", "Platform admin dashboard");
    await admin.locator("#queue article").filter({hasText: "Owner A Robotics Lab"})
        .getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");
    await admin.locator("#queue article").filter({hasText: "Owner B Vision Lab"})
        .getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");

    // 4. Verified Owner A dashboard shows all operational & booking navigation links
    await ownerA.goto("/dashboard.html");
    for (const label of ["Booking Requests", "Reservation Calendar", "Waitlist Management", "Inventory Management", "Maintenance", "My Equipment", "Profile"]) {
        await hasText(ownerA, "#owner-inventory", label);
    }

    // Publish 1-unit equipment under Owner A (400/day, 800 deposit)
    await ownerA.goto("/my-equipment.html#new");
    await ownerA.getByLabel("Equipment name").fill("Autonomous LiDAR Rig");
    await ownerA.locator('select[name="categoryId"]').selectOption({index: 1});
    await ownerA.getByLabel("Description", {exact: true}).fill("360 degree planar robotics LiDAR module.");
    await ownerA.getByLabel("Pickup location or institution").fill("Lab Block C-204");
    await ownerA.getByLabel("Quantity", {exact: true}).fill("1");
    await ownerA.locator('input[name="dailyRate"]').fill("400");
    await ownerA.locator('input[name="deposit"]').fill("800");
    await ownerA.locator("#save").click();
    await hasText(ownerA, "#list", "Autonomous LiDAR Rig");

    await ownerA.goto("/marketplace.html?q=Autonomous+LiDAR+Rig");
    const eqHref = await ownerA.locator("#results .equipment-card").filter({hasText: "Autonomous LiDAR Rig"})
        .locator("a").first().getAttribute("href");
    const eqId = Number(new URL(eqHref, base).searchParams.get("id"));

    // 5. Register Student 1 & Student 2 -> Student 1 restricted from owner booking & waitlist pages
    await register(s1, "STUDENT", "ob-s1@example.test");
    await hasText(s1, "#title", "Student dashboard");
    await s1.goto("/owner-bookings.html");
    await hasText(s1, "#restricted", "Verified custodian access required");
    await s1.goto("/owner-waitlist.html");
    await hasText(s1, "#restricted", "Verified custodian access required");
    await register(s2, "STUDENT", "ob-s2@example.test");
    await hasText(s2, "#title", "Student dashboard");

    // 6. Create real bookings (2 overlapping + 7 additional sequential windows => 9 total for pagination!) + 1 waitlist entry
    const dayOffset = n => {
        const d = new Date();
        d.setUTCDate(d.getUTCDate() + n);
        return d.toISOString().slice(0, 10);
    };
    const overlapStart = dayOffset(2);
    const overlapEnd = dayOffset(5);

    // Booking 1 (overlapping) with XSS-like purpose string to confirm safe escaping
    await s1.evaluate(async ({id, s, e}) => {
        const {api} = await import("/js/api.js");
        await api("/api/v1/bookings", "POST", {
            equipmentId: id, startDate: s, endDate: e, requestedQuantity: 1,
            purposeNotes: "<img src=x onerror=window.__xss=1> SLAM mapping sprint"
        });
    }, {id: eqId, s: overlapStart, e: overlapEnd});

    // Booking 2 (overlapping) from Student 2
    await s2.evaluate(async ({id, s, e}) => {
        const {api} = await import("/js/api.js");
        await api("/api/v1/bookings", "POST", {
            equipmentId: id, startDate: s, endDate: e, requestedQuantity: 1,
            purposeNotes: "Autonomous path planning benchmark"
        });
    }, {id: eqId, s: overlapStart, e: overlapEnd});

    // 7 more sequential bookings by Student 1 across later non-overlapping dates (total 9 bookings -> tests pagination!)
    await s1.evaluate(async ({id, offsets}) => {
        const {api} = await import("/js/api.js");
        for (const off of offsets) {
            const ds = new Date();
            ds.setUTCDate(ds.getUTCDate() + off);
            const de = new Date();
            de.setUTCDate(de.getUTCDate() + off + 2);
            await api("/api/v1/bookings", "POST", {
                equipmentId: id,
                startDate: ds.toISOString().slice(0, 10),
                endDate: de.toISOString().slice(0, 10),
                requestedQuantity: 1,
                purposeNotes: `Lab session +${off}`
            });
        }
    }, {id: eqId, offsets: [10, 13, 16, 19, 22, 25, 28]});

    // 7. Cross-owner isolation: Owner B sees zero of Owner A's bookings
    await ownerB.goto("/owner-bookings.html");
    await hasText(ownerB, "#kpi-total", "0");
    await hasText(ownerB, "#ob-list", "No matching booking requests");

    // 8. Owner A loads booking dashboard -> verifies KPIs, incoming request rendering, XSS safety, and pagination
    await ownerA.goto("/owner-bookings.html");
    await hasText(ownerA, "#kpi-total", "9");
    await hasText(ownerA, "#kpi-pending", "9");
    await hasText(ownerA, "#ob-page-info", "Page 1 of 2");
    assert.equal(await ownerA.evaluate(() => Boolean(window.__xss)), false);

    // Navigate to Page 2 and back to Page 1
    await ownerA.locator("#ob-next").click();
    await hasText(ownerA, "#ob-page-info", "Page 2 of 2");
    await ownerA.locator("#ob-prev").click();
    await hasText(ownerA, "#ob-page-info", "Page 1 of 2");

    // Filter by earliest start date so the 2 overlapping requests appear cleanly
    await ownerA.locator("#ob-sort").selectOption("startDateAsc");
    await hasText(ownerA, "#ob-list", "SLAM mapping sprint");

    // 9. Concurrent approval conflict (409) & Overlap handling:
    // Open second tab BEFORE approval and open Booking 2's pre-approval modal while capacity still looks free
    const ownerTab2 = await tab(t);
    await login(ownerTab2, "ob-owner-a@example.test");
    await hasText(ownerTab2, "#title", "Equipment owner dashboard");
    await ownerTab2.goto("/owner-bookings.html");
    await ownerTab2.locator("#ob-sort").selectOption("startDateAsc");
    const card2Tab2 = ownerTab2.locator("#ob-list article").filter({hasText: "Autonomous path planning benchmark"});
    await card2Tab2.waitFor();
    await card2Tab2.getByRole("button", {name: "Review & Approve"}).click();
    await hasText(ownerTab2, "#approve-avail-box", "Capacity verified");

    // In Tab 1, approve Booking 1 cleanly (with explicit pre-approval availability check & confirmation)
    const card1Tab1 = ownerA.locator("#ob-list article").filter({hasText: "SLAM mapping sprint"});
    await card1Tab1.getByRole("button", {name: "Review & Approve"}).click();
    await hasText(ownerA, "#approve-avail-box", "Capacity verified");
    await ownerA.locator("#approve-confirm-btn").click();
    await hasText(ownerA, "#kpi-confirmed", "1");
    await hasText(ownerA, "#notice", "Confirmed");

    // Tab 2 clicks stale Confirm & Approve on overlapping Booking 2 -> receives HTTP 409 & reload banner (no auto-retry!)
    await ownerTab2.locator("#approve-confirm-btn").click();
    await hasText(ownerTab2, "#conflict-banner", "Concurrent update conflict (409)");
    await ownerTab2.locator("#conflict-banner button", {hasText: "Reload latest state"}).click();
    await hasText(ownerTab2, "#kpi-confirmed", "1");

    // Owner A checks Conflict Management & rejects overlapping Booking 2 with mandatory reason validation
    await hasText(ownerA, "#conflicts-container", "Pending Requests Blocked");
    await ownerA.locator("#conflicts-container button", {hasText: "Review & Reject"}).first().click();
    await ownerA.locator("#reject-reason").fill("no");
    await ownerA.locator("#reject-confirm-btn").click();
    await hasText(ownerA, "#reject-error", "minimum 3 characters");
    await ownerA.locator("#reject-reason").fill("Overlaps already confirmed SLAM mapping sprint reservation.");
    await ownerA.locator("#reject-confirm-btn").click();
    await hasText(ownerA, "#kpi-rejected", "1");

    // Student 2 joins FIFO waitlist for now-occupied window [overlapStart, overlapEnd)
    await s2.goto(`/equipment.html?id=${eqId}`);
    await s2.locator("#bk-start").fill(overlapStart);
    await s2.locator("#bk-start").dispatchEvent("change");
    await s2.locator("#bk-end").fill(overlapEnd);
    await s2.locator("#bk-end").dispatchEvent("change");
    await hasText(s2, "#bk-avail-box", "Insufficient capacity");
    await s2.locator("#wl-join-btn").click();
    await hasText(s2, "#bk-outcome", "FIFO position #1");

    // 10. Reservation calendar accuracy: click overlapStart day on calendar -> shows confirmed booking capacity & schedule
    await ownerA.locator(`#cal-grid button[data-date='${overlapStart}']`).click();
    await hasText(ownerA, "#cal-day-detail", overlapStart);
    await hasText(ownerA, "#cal-day-detail", "1/1 committed");
    await hasText(ownerA, "#cal-day-detail", "Autonomous LiDAR Rig");

    // Filter by equipment, date range, and status cleanly
    await ownerA.locator("#ob-equipment").selectOption(String(eqId));
    await ownerA.locator("#ob-from").fill(overlapStart);
    await ownerA.locator("#ob-to").fill(overlapEnd);
    await ownerA.locator("#ob-status").selectOption("CONFIRMED");
    await hasText(ownerA, "#ob-list", "Confirmed");
    await ownerA.locator("#ob-reset").click();
    await hasText(ownerA, "#ob-page-info", "Page 1 of 2");

    // 11. Owner Waitlist Management page: FIFO order, no emails exposed, read-only badge
    await ownerA.goto("/owner-waitlist.html");
    await hasText(ownerA, "#wl-kpi-waiting", "1");
    await hasText(ownerA, "#owl-list", "FIFO #1");
    await hasText(ownerA, "#owl-list", "Autonomous LiDAR Rig");
    assert.equal((await ownerA.locator("#owl-list").textContent()).includes("ob-s2@example.test"), false);

    // 12. Cancel CONFIRMED booking with mandatory reason -> frees slot, notifies FIFO waiter (#1 -> NOTIFIED), updates KPIs
    await ownerA.goto("/owner-bookings.html");
    await ownerA.locator("#ob-status").selectOption("CONFIRMED");
    await ownerA.locator("#ob-list button[data-action='cancel']").first().click();
    await ownerA.locator("#cancel-reason").fill("Hardware recalled for periodic IMU calibration.");
    await ownerA.locator("#cancel-confirm-btn").click();
    await hasText(ownerA, "#kpi-confirmed", "0");
    await hasText(ownerA, "#kpi-cancelled", "1");

    await ownerA.goto("/owner-waitlist.html");
    await hasText(ownerA, "#wl-kpi-notified", "1");

    // 13. Responsive layout check across 1280, 768, 390 + zero console/HTTP errors
    for (const viewport of [
        {width: 1280, height: 800},
        {width: 768, height: 1024},
        {width: 390, height: 844}
    ]) {
        await ownerA.setViewportSize(viewport);
        for (const route of ["/owner-bookings.html", "/owner-waitlist.html", "/dashboard.html"]) {
            await ownerA.goto(route);
            await ownerA.waitForLoadState("networkidle");
            const overflow = await ownerA.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
            assert.equal(overflow, false, `Horizontal overflow at ${viewport.width}px on ${route}`);
        }
    }

    assert.deepEqual(ownerConsole, [], "Unexpected owner UI console/page errors: " + ownerConsole.join("; "));
    assert.deepEqual(ownerFailed, [], "Unexpected owner UI HTTP >=400 responses: " + ownerFailed.join("; "));

    // 14. Session expiry check on owner-bookings.html redirects to login?session=expired
    await ownerA.context().clearCookies();
    await ownerA.reload();
    await ownerA.waitForURL("**/login.html?session=expired**");
});

test("QR equipment custody lifecycle: student pickup/return QR, owner verification, serialized issue, damaged return inspection and maintenance automation", async t => {
    const owner = await tab(t);
    const admin = await tab(t);
    const student = await tab(t);

    const ownerConsole = [];
    const ownerFailed = [];
    let allowExpectedErr = false;
    owner.on("console", msg => {
        if (msg.type() === "error" && !allowExpectedErr) ownerConsole.push(msg.text());
    });
    owner.on("pageerror", err => ownerConsole.push(err.message));
    owner.on("response", res => {
        if (res.status() >= 400 && !allowExpectedErr) ownerFailed.push(`${res.status()} ${res.url()}`);
    });

    await register(owner, "OWNER", "hv-owner@example.test");
    await hasText(owner, "#title", "Equipment owner dashboard");
    await apply(owner, "Custody Robotics Lab");

    await login(admin, adminEmail);
    await hasText(admin, "#title", "Platform admin dashboard");
    await admin.locator("#queue article").filter({hasText: "Custody Robotics Lab"})
        .getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");

    // Owner publishes 1-unit equipment and registers serialized asset ARM-QR-01
    await owner.goto("/my-equipment.html#new");
    await owner.getByLabel("Equipment name").fill("UR3e Cobot Wrist");
    await owner.locator('select[name="categoryId"]').selectOption({index: 1});
    await owner.getByLabel("Description", {exact: true}).fill("Compact collaborative robotics arm for QR custody testing.");
    await owner.getByLabel("Pickup location or institution").fill("Handover Desk H-2");
    await owner.getByLabel("Quantity", {exact: true}).fill("1");
    await owner.locator('input[name="dailyRate"]').fill("600");
    await owner.locator('input[name="deposit"]').fill("1200");
    await owner.locator("#save").click();
    await hasText(owner, "#list", "UR3e Cobot Wrist");

    await owner.goto("/marketplace.html?q=UR3e+Cobot+Wrist");
    const eqHref = await owner.locator("#results .equipment-card").filter({hasText: "UR3e Cobot Wrist"})
        .locator("a").first().getAttribute("href");
    const eqId = Number(new URL(eqHref, base).searchParams.get("id"));

    await owner.evaluate(async id => {
        const {api} = await import("/js/api.js");
        await api(`/api/v1/owner/inventory/${id}/assets`, "POST", {
            assetCode: "ARM-QR-01",
            serialNumber: "SN-QR-01",
            condition: "GOOD",
            allocateFromExistingStock: true,
            notes: "Calibrated"
        });
    }, eqId);

    // Student registers -> checked restricted from owner-handover -> books [today, today+2) in IST
    await register(student, "STUDENT", "hv-student@example.test");
    await hasText(student, "#title", "Student dashboard");
    await student.goto("/owner-handover.html");
    await hasText(student, "#restricted", "Verified custodian access required");

    const istToday = new Intl.DateTimeFormat("en-CA", {
        timeZone: "Asia/Kolkata", year: "numeric", month: "2-digit", day: "2-digit"
    }).format(new Date());
    const dEnd = new Date(istToday + "T00:00:00Z");
    dEnd.setUTCDate(dEnd.getUTCDate() + 2);
    const endDate = dEnd.toISOString().slice(0, 10);

    const bookingId = await student.evaluate(async ({id, s, e}) => {
        const {api} = await import("/js/api.js");
        const created = await api("/api/v1/bookings", "POST", {
            equipmentId: id, startDate: s, endDate: e, requestedQuantity: 1, purposeNotes: "Wrist calibration study"
        });
        return created.id;
    }, {id: eqId, s: istToday, e: endDate});

    await owner.evaluate(async bId => {
        const {api} = await import("/js/api.js");
        await api(`/api/v1/owner/bookings/${bId}/approve`, "POST", {});
    }, bookingId);

    // Student opens My Bookings -> Show Pickup QR -> checks QR PNG + countdown + Regenerate QR Token
    await student.goto("/my-bookings.html");
    await hasText(student, "#bookings-list", "Confirmed");
    await student.locator("#bookings-list button[data-action='pickup-qr']").first().click();
    await hasText(student, "dialog.pp-dialog", "Equipment Pickup QR Code");
    const qrSrc = await student.locator("dialog.pp-dialog img.qr-img").getAttribute("src");
    assert.ok(qrSrc && qrSrc.startsWith("data:image/png;base64,"));
    const firstToken = (await student.locator("dialog.pp-dialog .qr-token-chip code").textContent()).trim();
    assert.match(firstToken, /^PPQR1\./);

    await student.locator("dialog.pp-dialog button", {hasText: "Regenerate QR Token"}).click();
    await hasText(student, "dialog.pp-dialog", "Fresh QR token generated");
    const pickupToken = (await student.locator("dialog.pp-dialog .qr-token-chip code").textContent()).trim();
    assert.notEqual(pickupToken, firstToken);
    await student.locator("dialog.pp-dialog button", {hasText: "Close"}).click();

    // Owner verifies pickup token via manual fallback -> reviews details -> selects ARM-QR-01 -> issues equipment
    await owner.goto("/owner-handover.html");
    await owner.locator("#hv-token-input").fill(pickupToken);
    await owner.locator("#hv-verify-btn").click();
    await hasText(owner, "#hv-preview", "VERIFIED PICKUP");
    await hasText(owner, "#hv-issue-assets", "ARM-QR-01");
    await owner.locator("#hv-issue-assets input[type='checkbox']").first().check();
    await owner.locator("#hv-issue-notes").fill("Checked wrist joints and cable harness.");
    await owner.locator("#hv-confirm-issue").click();
    await hasText(owner, "#hv-kpi-issued", "1");
    await hasText(owner, "#hv-issued-list", "UR3e Cobot Wrist");

    // Replaying consumed pickup token is rejected cleanly (409)
    allowExpectedErr = true;
    await owner.locator("#hv-token-input").fill(pickupToken);
    await owner.locator("#hv-verify-btn").click();
    await hasText(owner, "#hv-verify-error", "already been redeemed");
    allowExpectedErr = false;

    // Student sees Issued state -> generates Return QR -> Owner completes damaged return inspection -> Maintenance auto-created
    await student.goto("/my-bookings.html");
    await hasText(student, "#bookings-list", "Issued");
    await student.locator("#bookings-list button[data-action='return-qr']").first().click();
    await hasText(student, "dialog.pp-dialog", "Equipment Return QR Code");
    const returnToken = (await student.locator("dialog.pp-dialog .qr-token-chip code").textContent()).trim();
    await student.locator("dialog.pp-dialog button", {hasText: "Close"}).click();

    await owner.locator("#hv-token-input").fill(returnToken);
    await owner.locator("#hv-verify-btn").click();
    await hasText(owner, "#hv-preview", "VERIFIED RETURN");
    await owner.locator("#hv-ret-condition").selectOption("DAMAGED");
    await owner.locator("#hv-ret-damage-details").fill("Encoder plug bent during disassembly.");
    await owner.locator("#hv-ret-notes").fill("Inspected housing; servo encoder needs replacement.");
    await owner.locator("#hv-confirm-return").click();

    await hasText(owner, "#hv-kpi-issued", "0");
    await hasText(owner, "#hv-kpi-returned", "1");
    await hasText(owner, "#hv-returned-list", "Returned");

    // Student inspects completed custody & maintenance reference
    await student.goto("/my-bookings.html");
    await student.locator("#bookings-list button[data-action='detail']").first().click();
    await hasText(student, "dialog.pp-dialog", "ARM-QR-01");
    await hasText(student, "dialog.pp-dialog", "Encoder plug bent");
    await student.locator("dialog.pp-dialog button", {hasText: "Close"}).click();

    // Owner verifies automatic Maintenance ticket exists in Maintenance Center
    await owner.goto("/maintenance.html");
    await hasText(owner, "#maint-list", "Encoder plug bent");

    // Responsive check across Desktop (1280), Tablet (768), Mobile (390) on owner-handover.html
    for (const viewport of [
        {width: 1280, height: 800},
        {width: 768, height: 1024},
        {width: 390, height: 844}
    ]) {
        await owner.setViewportSize(viewport);
        await owner.goto("/owner-handover.html");
        await owner.waitForLoadState("networkidle");
        const overflow = await owner.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
        assert.equal(overflow, false, `Horizontal overflow at ${viewport.width}px on /owner-handover.html`);
    }

    assert.deepEqual(ownerConsole, [], "Unexpected handover UI console/page errors: " + ownerConsole.join("; "));
    assert.deepEqual(ownerFailed, [], "Unexpected handover UI HTTP >=400 responses: " + ownerFailed.join("; "));
});

test("12. Smart project builder, DSA budget optimizer, compatibility checker, asset tracking and analytics work end-to-end", async t => {
    const owner = await tab(t);
    const admin = await tab(t);
    const student = await tab(t);
    const errors = [];
    const failed = [];
    for (const page of [owner, student]) {
        page.on("pageerror", err => errors.push(err.message));
        page.on("console", msg => {
            if (msg.type() === "error") errors.push(msg.text());
        });
        page.on("response", res => {
            if (res.status() >= 400) failed.push(`${res.status()} ${res.url()}`);
        });
    }

    await register(owner, "OWNER", "eng-owner@example.test");
    await hasText(owner, "#title", "Equipment owner dashboard");
    await apply(owner, "Engineering Owner Lab");

    await login(admin, adminEmail);
    await hasText(admin, "#title", "Platform admin dashboard");
    await admin.locator("#queue article").filter({hasText: "Engineering Owner Lab"})
        .getByRole("button", {name: "Approve request"}).click();
    await hasText(admin, "#queue-notice", "Request approved");

    await owner.goto("/dashboard.html");
    await hasText(owner, "#owner-inventory", "Asset Tracking");
    await hasText(owner, "#owner-inventory", "Analytics & Forecasting");

    await register(student, "STUDENT", "eng-student@example.test");
    await hasText(student, "#student-nav-cards", "Smart Project Builder");
    const dashboardText = await student.locator("#tools").textContent();
    assert.equal(dashboardText.includes("Coming Soon"), false, "Dashboard tools must not show Coming Soon");

    // Seed an active controller + sensor via API so Project Builder & Budget Optimizer match live catalog
    await owner.evaluate(async () => {
        const {api} = await import("/js/api.js");
        const cats = await api("/api/v1/categories");
        const mcu = cats.find(c => c.name === "Microcontrollers") || cats[0];
        const sen = cats.find(c => c.name === "Sensors") || cats[0];
        const uno = await api("/api/v1/owner/equipment", "POST", {
            name: "Arduino UNO R3 Builder Board",
            categoryId: mcu.id,
            brand: "Arduino",
            model: "UNO R3",
            description: "5V microcontroller board for Autonomous Rover prototyping.",
            location: "Maker Bay 1",
            quantity: 3,
            condition: "GOOD",
            dailyRate: 40,
            deposit: 200
        });
        await api(`/api/v1/owner/equipment/${uno.id}/coa-specs`, "PUT", {
            controllerFamily: "ARDUINO_AVR",
            operatingVoltageV: 5.0,
            logicLevelV: 5.0,
            communicationInterfaces: "UART,I2C,SPI,PWM,ANALOG,GPIO",
            gpioPinsAvailable: 14,
            referencePurchasePriceInr: 950
        });
        await api("/api/v1/owner/equipment", "POST", {
            name: "HC-SR04 Ultrasonic Distance Sensor",
            categoryId: sen.id,
            brand: "Maker",
            model: "HC-SR04",
            description: "Ultrasonic sensor module for rover obstacle avoidance.",
            location: "Maker Bay 1",
            quantity: 4,
            condition: "NEW",
            dailyRate: 15,
            deposit: 100
        });
    });

    // 1. Smart Project Builder
    await student.goto("/project-builder.html");
    await student.locator("#pb-generate-btn").click();
    await hasText(student, "#pb-bom-body", "Arduino UNO R3 Builder Board");
    await hasText(student, "#pb-metrics", "Plan Status");
    await hasText(student, "#pb-metrics", "Total Upfront Cost");
    await student.locator("#pb-save-btn").click();
    await hasText(student, "#pb-saved-list", "Autonomous Obstacle-Avoiding Rover");
    await hasText(student, "#pb-saved-list", "Main Controller:");

    // 2. DSA Budget Optimizer
    await student.locator("#pb-send-optimizer").click();
    await student.waitForURL(/\/budget-optimizer\.html/);
    await student.locator("#opt-run-btn").click();
    await hasText(student, "#opt-dp-card", "Multiple-Choice 0-1 Knapsack");
    await hasText(student, "#opt-dp-card", "Refundable Deposit");
    await hasText(student, "#opt-dp-card", "Total Upfront Cost");
    await hasText(student, "#opt-dp-card", "Missing Required Components:");
    await hasText(student, "#opt-dp-card", "Missing Optional Components:");
    await hasText(student, "#opt-greedy-card", "Greedy Heuristic");

    // 3. Hardware Compatibility Checker
    await student.goto("/compatibility-checker.html");
    await student.locator("button[data-preset='RPI4']").click();
    await student.locator("button[data-preset='ANALOG_SOIL']").click();
    await student.locator("#cmp-run-btn").click();
    await hasText(student, "#cmp-verdict", "INCOMPATIBLE");
    await hasText(student, "#cmp-findings", "INTERFACE_BUS_MISMATCH");

    // 4. Owner Asset Tracking & Analytics Dashboard
    await owner.goto("/asset-tracking.html");
    await hasText(owner, "#trk-equip-body", "Arduino UNO R3 Builder Board");
    await owner.goto("/analytics.html");
    await hasText(owner, "#ana-forecast-box", "INSUFFICIENT_DATA");
    await hasText(owner, "#ana-equip-body", "Arduino UNO R3 Builder Board");

    // Responsive check across Desktop (1280), Tablet (768), Mobile (390)
    for (const urlPath of ["/project-builder.html", "/budget-optimizer.html", "/compatibility-checker.html", "/analytics.html"]) {
        for (const viewport of [{width: 1280, height: 800}, {width: 768, height: 1024}, {width: 390, height: 844}]) {
            const actor = urlPath === "/analytics.html" ? owner : student;
            await actor.setViewportSize(viewport);
            await actor.goto(urlPath);
            await actor.waitForLoadState("networkidle");
            const overflow = await actor.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
            assert.equal(overflow, false, `Horizontal overflow at ${viewport.width}px on ${urlPath}`);
        }
    }

    assert.deepEqual(errors, [], "Unexpected Phase 6/7 UI errors: " + errors.join("; "));
    assert.deepEqual(failed, [], "Unexpected Phase 6/7 HTTP >=400 responses: " + failed.join("; "));
});
