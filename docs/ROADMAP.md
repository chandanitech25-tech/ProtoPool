# ProtoPool — Development Roadmap

## Phase 1: Foundation & Architecture (Completed)
- Verify environment (Java 25 LTS, Maven, MySQL, Python, Git).
- Establish project-level Java 25 + Maven Wrapper compatibility.
- Initialize Spring Boot 3.5 modular monolith (`common`, `config`, `health`).
- Configure MySQL connection via environment variables + optional `dev` fallback profile.
- Build `/api/v1/health` and `/api/v1/health/ping` and foundational JUnit 5 + Mockito tests.

## Phase 2: Identity, Verification, MySQL & Dashboards (Completed)
- Provision dedicated MySQL `protopool` database and least-privilege `protopool_app` user (`database/setup_mysql.py`).
- Implement `users` and `verification_requests` entities, repositories, services, and REST controllers.
- Implement BCrypt hashing, `HttpOnly` JWT cookies, Cookie-to-Header CSRF, brute-force login throttling, and `AdminBootstrapRunner`.
- Implement RBAC for `STUDENT`, `OWNER`, `CLUB_ADMIN`, and `PLATFORM_ADMIN`.
- Build login, registration, profile, verification status, admin diagnostics, and role-based dashboards + Playwright & MySQL restart tests.

## Phase 3: Equipment Marketplace, Owner Inventory & Wishlist (Completed)
- Run additive `V003__equipment_marketplace.sql` migration (`equipment_categories`, `equipment_listings`, `equipment_specifications`, `equipment_wishlist`) + 12 seeded categories.
- Implement public search/filtering/sorting/pagination (`GET /api/v1/equipment`), details, categories, and wishlist CRUD.
- Implement verified owner/club listings (`/api/v1/owner/equipment/**`) with `@Version` optimistic locking, cross-owner isolation, and sanitized JPEG upload pipeline (`LocalListingImages`).
- Build customer homepage (`index.html`), `marketplace.html`, `equipment.html`, `my-equipment.html`, `wishlist.html`, `.webp` sample/fallback assets, and opt-in `DemoEquipmentSeeder`.

## Phase 4: Inventory, Concurrency, Maintenance & SaaS Workspace (Completed)
- **4A–4B (Inventory Architecture & Backend):** Apply `V004__inventory_management.sql` (`equipment_inventory`, `equipment_assets`, `inventory_movements`, `maintenance_records`), backfill existing listings, enforce single authoritative stock buckets (`BULK`, `SERIALIZED`, `HYBRID`), asset registration, low-stock thresholds, and immutable audit ledger.
- **4C (Concurrency Safety & DSA):** Enforce strict canonical lock hierarchy (`EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord`), map `@Version`/`PESSIMISTIC_WRITE`/unique constraint conflicts cleanly to `409 Conflict`, add multithreaded H2 & real MySQL InnoDB concurrency suites, and document Big-O analysis (`docs/CONCURRENCY_AND_DSA.md`).
- **4D (Maintenance Lifecycle Backend):** Implement full damage reporting & repair lifecycle (`OPEN`, `IN_PROGRESS`, `COMPLETED`, `RETIRED`, `CANCELLED`), INR `BigDecimal` cost summaries, anti-bypass guards on generic `/adjust`, and concurrent completion/cancellation protection (`docs/MAINTENANCE.md`).
- **4E–4H (SaaS Owner Workspace, Server CSV Exports & Showcase):** Build `inventory.html` & `maintenance.html`, streaming formula-safe server CSV exports (`CsvExportService`), opt-in showcase seeder (`DemoWorkspaceSeeder`), full Playwright Chrome responsive/workflow verification, and security QA.

## Phase 5: Rental Booking Engine, FIFO Waitlist & QR Issue/Return Tracking (Completed)
- **5A (Completed):** `V005__rental_bookings.sql` (`bookings`, `booking_items`, `waitlist_queue`), `O(n log n)` sweep-line date availability engine (`Asia/Kolkata`), and `BigDecimal` quotation service (`c2df981`).
- **5B (Completed):** Concurrency-safe `PENDING` student booking submission, immutable price snapshots, active duplicate protection, and isolated retrieval/summary APIs (`329c433`).
- **5C (Completed):** Owner approval/rejection, atomic idempotent student/owner cancellation, stock conflict safety checks, and scheduled pending booking expiry (`c2df981`).
- **5D (Completed):** Persistent FIFO waitlist queue (`idx_waitlist_fifo`), `AFTER_COMMIT` promotions on booking cancellation/expiry/maintenance/stock growth, strict head-of-line blocking, notification expiry scheduler, and atomic conversion into `PENDING` bookings.
- **5E (Completed):** Interactive rental availability & quotation panel (`equipment.html`), `my-bookings.html`, `my-waitlist.html`, `notifications.html`, student notification bell, upgraded Student Hub on `dashboard.html`, and Playwright E2E regression tests (`25d06e6`).
- **5F (Completed):** Owner Booking Requests, Pre-Approval Availability Verification, Mandatory Rejection & Cancellation Flows, IST Reservation Calendar (`/api/v1/owner/bookings/calendar`), Confirmed vs Pending Conflict Management (`/api/v1/owner/bookings/conflict-report`), Owner Read-Only FIFO Waitlist Workspace (`owner-waitlist.html`), unified owner sidebar navigation, and Playwright E2E + Java integration verification (`885885b`).
- **5G (Completed):** Cryptographic single-use QR pickup/return tokens (`QrCodeService` via local ZXing), serialized & bulk `CONFIRMED -> ISSUED -> RETURNED` physical stock handover, mandatory return condition inspections, automatic damaged-return `MaintenanceRecord` creation, overdue detection, `V006__equipment_custody_and_qr.sql`, upgraded `my-bookings.html`, and dedicated `owner-handover.html` QR workspace.
- **5H (Completed):** End-to-end QR custody, overdue detection, booking/waitlist stabilization, and Phase 5 Git checkpoint (`6e4b278`).

## Phase 6: Intelligent Engineering Suite & Unified Asset Tracking (Completed)
- **6A (Smart Project Builder):** Deterministic starter robotics/IoT templates, real catalog BOM matching, rent-vs-sourced-purchase comparisons, and persistent `project_plans` / `project_plan_items` CRUD (`V007__engineering_suite_and_specs.sql`).
- **6B (DSA Budget Optimizer):** Multiple-Choice 0-1 Knapsack Dynamic Programming (`O(M * B_u * K)`) compared side-by-side with Greedy value-per-rupee heuristic (`O(N log N)`) over live catalog stock and date availability.
- **6C (Hardware Compatibility Checker):** Structured `equipment_coa_specs` metadata + rule-based COA engine verifying voltage rails, logic levels (`3.3V`/`5V`), `I2C`/`SPI`/`UART`/`PWM`/`ANALOG` buses, GPIO pin budgets, current draw, motor drivers, and connectors with explicit `INSUFFICIENT_INFO` reporting.
- **6D (Unified Asset Tracking):** Reuses QR custody, serialized assets, inventory movements, and maintenance records in `asset-tracking.html`.

## Phase 7: Python Pandas/NumPy Analytics & Demand Forecasting (Completed)
- Implemented `analytics/protopool_analytics.py` (`pandas` + `numpy`) and `OwnerAnalyticsService` (`/api/v1/owner/analytics/report`, `/export` CSV, `analytics.html`).
- Enforces honest financial separation (estimated rental value vs deposits), verified-only student savings (zero fake retail prices), zero-division guards, and `INSUFFICIENT_DATA` forecasting honesty when historical windows are sparse.

## Phase 8: Final Bug Audit, Engineering Hardening & Deployment Readiness (Completed)
- Fixed booking/waitlist/handover image `404` resolution (`booking-shared.js`), future-date availability filtering & large-budget overflow guards in `BudgetOptimizerService` / `ProjectBuilderService`, `OwnerTrackingService` N+1 assignment queries, and multi-tab shared-cookie clarity in `workspace.js`.
- Added shared `SlotMatchingSupport` enforcing category, component-role, and whole-token technical keyword matching across Project Builder and DSA Budget Optimizer, unified DP & Greedy utility scoring, exposed Rental/Deposit/Upfront/Remaining cost metrics, separated Missing Required vs Optional slots, and corrected `DemoWorkspaceSeeder` category mappings (`Laboratory Equipment`, `Sensors`, `IoT Modules`).
- Configured memory-bounded `JAVA_OPTS` in `Dockerfile` and added `render.yaml` (`512 MB` Docker web service, `/api/v1/health`).

## Planned Future Scope (Explicitly Excluded from Simulation)
- Online payment gateway checkout, automated security deposit refund transfers, hardware damage insurance underwriting, and managed cloud object storage (S3/Blob) for persistent uploaded listing photos.
