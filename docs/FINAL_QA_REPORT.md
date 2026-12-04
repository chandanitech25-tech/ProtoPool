# ProtoPool — Final Bug Audit, QA & Production Readiness Report

**Product:** ProtoPool — Robotics & Innovation Resource Sharing Platform ("Don't buy innovation. Share it.")  
**Audit Date:** 2026-12-05  
**Environment Verified Locally:** macOS (`zsh`), Java 25, Spring Boot `3.5.16`, MySQL 8+ (`20` tables, `V003`–`V007` applied), Python 3 (`pandas`, `numpy`), Google Chrome (Playwright Headless)

---

## 1. Genuine Bugs Found & Fixed

### Bug #1 (High — UI / Assets): HTTP `404` & Broken `<img>` Errors on Booking, Waitlist, and Handover Pages
- **Affected Files:** `frontend/js/booking-shared.js`, consumers `my-bookings.js`, `my-waitlist.js`, `owner-bookings.js`, `owner-waitlist.js`, `owner-handover.js`
- **Root Cause:** `renderEquipmentImage(container, equipmentId, name, imageKey)` blindly built `/api/v1/equipment/{id}/image` whenever `imageKey` was truthy. For demo/sample catalog items (`imageKey` starting with `"sample-"`), no disk image exists in `LocalListingImages`, causing HTTP `404` console/network errors on all 5 booking, waitlist, and handover workspaces.
- **Fix Applied:** Added `resolveEquipmentImageUrl(equipmentId, imageKey)` in `frontend/js/booking-shared.js` to map `"sample-*"` keys cleanly to `/assets/samples/*.webp` and missing/empty keys to `/assets/equipment-fallback.webp`, keeping `onerror` fallback protection for uploaded `/api/v1/equipment/{id}/image` entries.

### Bug #2 (High — Domain Logic): Premature Stock Exclusion for Future-Date Project Planning & Budget Optimization
- **Affected Files:** `backend/src/main/java/com/protopool/engineering/service/BudgetOptimizerService.java`, `backend/src/main/java/com/protopool/engineering/service/ProjectBuilderService.java`
- **Root Cause:** Both services checked `if (stock < qty) continue;` against *today's* `availableQuantity` before evaluating date-range availability via `BookingAvailabilityService`. Active equipment temporarily checked out today (`availableQuantity == 0`) was falsely excluded even when `startDate`/`endDate` fell in a future free window.
- **Fix Applied:** Guarded the immediate `stock < qty` filter to execute only when `startDate == null || endDate == null`. When dates are specified, `BookingAvailabilityService.checkAvailability(...)` governs date-window capacity accurately (still excluding permanently damaged, maintenance, retired, or overlapping-booked units). Added regression test coverage in `EngineeringAndAnalyticsIntegrationTest`.

### Bug #3 (Medium — Arithmetic Overflow Risk): Integer Overflow on Large DP Optimization Budgets
- **Affected File:** `backend/src/main/java/com/protopool/engineering/service/BudgetOptimizerService.java`
- **Root Cause:** `computeDiscretizationStep`, `toCostUnits`, and `capacityUnits` called `.intValue()` on `BigDecimal` budgets validated up to 10 integer digits (`<= 9,999,999,999.00`), overflowing signed 32-bit `Integer.MAX_VALUE` on budgets above ₹2.14B.
- **Fix Applied:** Switched discretization calculations to `longValue()` clamped safely against `MAX_DP_STATES` and `Integer.MAX_VALUE`. Added a ₹3,000,000,000.00 regression case in `EngineeringAndAnalyticsIntegrationTest`.

### Bug #4 (Medium — Database Performance / N+1 Query): Per-Asset Assignment Query Loop
- **Affected Files:** `backend/src/main/java/com/protopool/booking/repository/BookingAssetAssignmentRepository.java`, `backend/src/main/java/com/protopool/tracking/service/OwnerTrackingService.java`
- **Root Cause:** `OwnerTrackingService.getWorkspace` executed `assignmentRepository.findByAssetIdOrderByAssignedAtDescIdDesc(asset.getId())` inside the `for (EquipmentAsset asset : assets)` loop (`1 + N` SQL queries per owner fleet).
- **Fix Applied:** Added `@EntityGraph` batch query `findAllByOwnerIdOrderByAssignedAtDescIdDesc(ownerId)` and grouped assignment history in memory by `asset.getId()` while preserving identical response structure.

### Bug #5 (High — Cloud Deployment / Container OOM Risk): Render Free Tier `512 MB` RAM Configuration
- **Affected Files:** `Dockerfile`, `render.yaml` (new), `docs/DEPLOYMENT_AND_GITHUB.md`
- **Root Cause:** `Dockerfile` previously hardcoded `-XX:MaxRAMPercentage=75.0` (~384 MB heap on 512 MB containers), leaving insufficient native headroom for Metaspace, thread stacks, and Python Pandas/NumPy subprocesses. Also no `render.yaml` Blueprint existed for Render Free Docker hosting.
- **Fix Applied:** Parameterized `JAVA_OPTS` in `Dockerfile` with memory-bounded defaults (`-XX:+UseSerialGC -XX:MaxRAMPercentage=45.0 -XX:MaxMetaspaceSize=96m -Xss512k -XX:ReservedCodeCacheSize=48m -XX:TieredStopAtLevel=1`) and added `render.yaml` (`runtime: docker`, `plan: free`, `healthCheckPath: /api/v1/health`, `DB_POOL_MAX=4`, and `PROTOPOOL_ANALYTICS_PYTHON_ENABLED=false` to use the built-in deterministic Java analytics engine inside 512 MB RAM).

### Bug #6 (Low — UI Consistency): Missing `Tracking`, `Analytics`, `Waitlist`, and `Browse equipment` Topbar Links
- **Affected Files:** `frontend/inventory.html`, `frontend/maintenance.html`, `frontend/owner-bookings.html`, `frontend/owner-waitlist.html`, `frontend/my-equipment.html`, `frontend/asset-tracking.html`, `frontend/analytics.html`
- **Fix Applied:** Aligned custodian `.custodian-nav` header navigation across owner workspace pages cleanly without modifying page layout semantics.

---

## 2. Verification & Test Results (Executed After Final Code Edits)

| Suite | Command / Scope | Result |
|---|---|---|
| **Java / H2 Unit & Integration (`Surefire`)** | `./mvnw -Pbrowser,mysql-smoke clean verify` | **98 passed**, 0 failed, 0 skipped |
| **Playwright Chrome E2E** | `backend/src/test/browser/regression.test.mjs` | **12 passed**, 0 failed, 0 skipped |
| **Real MySQL Integration (`Failsafe`)** | `6` `*IT.java` concurrency & persistence specs | **6 passed**, 0 failed, 0 skipped |
| **Python Setup & Analytics (`unittest`)** | `database/test_setup_mysql.py` & `analytics/test_analytics.py` | **5 passed** (3 + 2), 0 failed |
| **Total Automated Assertions** | Combined post-fix verification run | **121 passed, 0 failed, 0 skipped** |
| **Full UI Chromium Audit (`1280`, `768`, `390`)** | 27 page-role views across all 24 HTML pages + demo workspace | **0 pages with anomalies** (`0` console errors, `0` HTTP `>=400`, `0` broken images, `0` horizontal overflow) |
| **Live MySQL Server (`127.0.0.1:8081`)** | Updated JAR (`ddl-auto=validate`), `/api/v1/health`, `/api/v1/bookings`, `/api/v1/owner/analytics/report` | Health HTTP `200` (`connected: true`), protected endpoints HTTP `401` |

---

## 3. Security & Secret Scan Audit

- Checked tracked Git files and working tree: **`.env` excluded**, `backend/target/` excluded, `0` hardcoded DB passwords, JWT secrets, or admin passwords in tracked source.
- Verified `SecurityConfig`: CSRF cookie token repository active for cookie auth, protected `/api/v1/owner/**`, `/api/v1/admin/**`, and `/api/v1/bookings/**` routes enforce authentication + RBAC (`401`/`403`), and `GlobalExceptionHandler` masks unhandled `500` server errors cleanly.
- Verified `JwtService`: refuses non-dev/test startup if `JWT_SECRET` is missing or shorter than 32 bytes.

---

## 4. Deployment Diagnostics & Honest Hosting Limitations

- **Vercel (`PYTHON_ENTRYPOINT_NOT_FOUND`):** Caused earlier by missing `Dockerfile.vercel` triggering Vercel's Python auto-detector on `analytics/`. Fixed by [Dockerfile.vercel](../Dockerfile.vercel) (`EXPOSE 80`, `PORT=80`).
- **Railway (`Free plan resource provision limit exceeded`):** Platform plan quota limitation on Railway's trial/free tier, not a ProtoPool defect.
- **Cloudflare (`Unauthorized — Tunnel not found`):** External `cloudflared` tunnel credential/authentication configuration issue, not an application defect.
- **Local `:8090` (`Port already in use`):** Port conflict with another running local process (`8081` verified free and serving cleanly).
- **Render Free Web Service (`512 MB`) & Ephemeral PaaS Notes:** Requires external TLS-enabled MySQL 8+ with schema `V003`–`V007` pre-applied, experiences spin-down cold starts after 15 min idle (pausing in-process `@Scheduled` sweeps while asleep), and stores custom uploaded images ephemerally unless attached to external object storage (sample `.webp` images are bundled inside the JAR).
- **Local Verification Boundary:** `docker` and `vercel` CLIs are not installed in this local macOS environment, so remote cloud deployment and container image execution must still be verified directly in Render/Vercel after deploy.
