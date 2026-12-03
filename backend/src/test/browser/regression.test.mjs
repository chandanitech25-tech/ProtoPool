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

    // Equipment detail page shows upcoming booking note without fake booking form
    await student.locator("#results .equipment-card").filter({hasText: "Bench Oscilloscope"}).locator("a").first().click();
    await hasText(student, ".upcoming-callout", "Rental booking · Coming soon");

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
