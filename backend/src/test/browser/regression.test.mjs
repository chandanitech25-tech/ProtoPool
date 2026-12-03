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
    assert.equal(data.database.engine, "H2");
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
