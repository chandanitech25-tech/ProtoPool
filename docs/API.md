# ProtoPool — REST API Reference (Phases 1–4)

All endpoints return a consistent `ApiResponse<T>` JSON envelope (`{ "success": boolean, "message": string, "data": T, "timestamp": ISO-8601 }`), except binary image downloads (`/api/v1/equipment/{id}/image`), UTF-8 CSV attachment downloads (`text/csv`), and `/actuator/health`. Optimistic version mismatches, pessimistic lock contention, and unique-constraint races return **HTTP `409 Conflict`**.

## 1. Health & Diagnostics

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/health` | Public | Minimal application & database connectivity summary (`UP` / `DEGRADED`) |
| `GET` | `/api/v1/health/ping` | Public | Lightweight reachability check (`pong`) |
| `GET` | `/api/v1/admin/diagnostics` | `PLATFORM_ADMIN` | Full runtime diagnostics (Java version, active Spring profile, DB engine/version, module list) |

## 2. Authentication & Session (`HttpOnly` JWT Cookie + CSRF)

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/auth/csrf` | Public | Issues `XSRF-TOKEN` cookie for browser state-changing requests |
| `GET` | `/api/v1/auth/session` | Public | Returns `{"authenticated": true\|false}` (`200 OK`, avoids anonymous `401` noise) |
| `POST` | `/api/v1/auth/register` | Public + CSRF | Registers `STUDENT`, `OWNER`, or `CLUB_ADMIN` (`PLATFORM_ADMIN` blocked with `403`); sets `HttpOnly` JWT cookie |
| `POST` | `/api/v1/auth/login` | Public + CSRF | Validates credentials with BCrypt + brute-force throttling (`429` after 5 failures); sets `HttpOnly` JWT cookie |
| `POST` | `/api/v1/auth/logout` | Public + CSRF | Clears `protopool_access_token` cookie |

## 3. User Profile, Dashboard & Verification

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/users/me` | Authenticated | Returns current user's profile (`UserProfileResponse`, never exposes `passwordHash`) |
| `PUT` | `/api/v1/users/me` | Authenticated | Updates permitted profile fields (`fullName`, `institutionName`, `phoneNumber`, `bio`) |
| `GET` | `/api/v1/users/me/dashboard` | Authenticated | Returns role-specific workspace summary & verification guidance |
| `GET` | `/api/v1/users/me/verification-requests` | Authenticated | Lists current user's verification submission history |
| `POST` | `/api/v1/users/me/verification-requests` | `OWNER` / `CLUB_ADMIN` | Submits or resubmits organizational verification request |
| `GET` | `/api/v1/users/me/privileged-access` | Verified `OWNER` / `CLUB_ADMIN` / `PLATFORM_ADMIN` | Confirms unlocked privileged custodian status (`403` otherwise) |

## 4. Platform Admin Verification Queue

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/admin/verification-requests` | `PLATFORM_ADMIN` | Lists verification queue (optional `?status=PENDING\|VERIFIED\|REJECTED`) |
| `POST` | `/api/v1/admin/verification-requests/{id}/approve` | `PLATFORM_ADMIN` | Atomically approves request & sets user `verificationStatus = VERIFIED` |
| `POST` | `/api/v1/admin/verification-requests/{id}/reject` | `PLATFORM_ADMIN` | Rejects request with required `remarks` & sets user `verificationStatus = REJECTED` |

## 5. Equipment Marketplace, Owner Inventory & Wishlist (Phase 3)

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/categories` | Public | Lists all 12 robotics & prototyping equipment categories |
| `GET` | `/api/v1/equipment` | Public | Searches/filters `ACTIVE` listings from verified active owners (`q`, `categoryId`, `minPrice`, `maxPrice`, `condition`, `location`, `sort=newest\|priceAsc\|priceDesc`, `page`, `size`) |
| `GET` | `/api/v1/equipment/{id}` | Public (active) / Owner (own inactive) | Returns full listing details and technical specifications (`404` for unauthorized inactive listings) |
| `GET` | `/api/v1/equipment/{id}/image` | Public (active) / Owner (own inactive) | Serves sanitized JPEG image bytes (`Cache-Control: no-store`) |
| `GET` | `/api/v1/owner/equipment` | Verified `OWNER` / `CLUB_ADMIN` | Lists the authenticated custodian's own equipment listings |
| `POST` | `/api/v1/owner/equipment` | Verified `OWNER` / `CLUB_ADMIN` | Creates a new equipment listing (`201 Created`) |
| `PUT` | `/api/v1/owner/equipment/{id}` | Listing Owner (`OWNER` / `CLUB_ADMIN`) | Updates own listing with optimistic `@Version` check (`409 Conflict` if stale, `404` if not owner) |
| `PATCH` | `/api/v1/owner/equipment/{id}/status` | Listing Owner (`OWNER` / `CLUB_ADMIN`) | Toggles `ACTIVE` / `INACTIVE` with `@Version` check |
| `POST` | `/api/v1/owner/equipment/{id}/image` | Listing Owner (`OWNER` / `CLUB_ADMIN`) | Uploads & re-encodes JPEG/PNG photo (≤ 4 MiB, ≤ 12 MP) with rollback cleanup |
| `GET` | `/api/v1/wishlist` | Authenticated | Returns saved public active listings for current user |
| `PUT` | `/api/v1/wishlist/{id}` | Authenticated | Saves active public listing idempotently to current user's wishlist |
| `DELETE` | `/api/v1/wishlist/{id}` | Authenticated | Removes listing from current user's wishlist |

## 6. Inventory Management & CSV Exports (Phase 4)

All endpoints require an authenticated, `ACTIVE`, admin-`VERIFIED` `OWNER` or `CLUB_ADMIN`.

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/v1/owner/inventory/summary` | Owner-wide stock totals & `LinkedHashMap` category breakdown |
| `GET` | `/api/v1/owner/inventory` | List owner equipment stock (`?q=&lowStockOnly=false`) |
| `GET` | `/api/v1/owner/inventory/low-stock` | List listings with `availableQuantity <= lowStockThreshold` |
| `GET` | `/api/v1/owner/inventory/{equipmentId}` | Stock detail, registered assets, and total movement count |
| `POST` | `/api/v1/owner/inventory/{equipmentId}/stock` | Add stock (`BULK`/`HYBRID`) with `@Version` check & audit movement |
| `POST` | `/api/v1/owner/inventory/{equipmentId}/adjust` | Status transition (`AVAILABLE`/`DAMAGED`/`MAINTENANCE`/`RETIRED`); blocks bypassing active maintenance tickets |
| `PATCH` | `/api/v1/owner/inventory/{equipmentId}/threshold` | Update low-stock alert threshold |
| `POST` | `/api/v1/owner/inventory/{equipmentId}/assets` | Register serialized asset (existing unit vs `+1` new acquisition) |
| `GET` | `/api/v1/owner/inventory/{equipmentId}/assets` | Search/filter assets (`?status=&q=`) |
| `GET` | `/api/v1/owner/inventory/{equipmentId}/assets/{assetId}` | Retrieve serialized asset details |
| `PUT` | `/api/v1/owner/inventory/{equipmentId}/assets/{assetId}` | Update serial/condition/notes with `@Version` check (`409` if stale) |
| `GET` | `/api/v1/owner/inventory/movements` | Owner-wide paginated audit ledger (`?page=0&size=20`) |
| `GET` | `/api/v1/owner/inventory/{equipmentId}/movements` | Equipment-specific paginated audit ledger |
| `GET` | `/api/v1/owner/inventory/export` | Stream UTF-8 formula-safe inventory CSV (`?q=&lowStockOnly=`) |
| `GET` | `/api/v1/owner/inventory/low-stock/export` | Stream UTF-8 low-stock CSV |
| `GET` | `/api/v1/owner/inventory/assets/export` | Stream filtered assets CSV (`?equipmentId=&status=&q=`) |
| `GET` | `/api/v1/owner/inventory/{equipmentId}/assets/export` | Stream single-equipment assets CSV (`?status=&q=`) |
| `GET` | `/api/v1/owner/inventory/movements/export` | Stream complete owner movement ledger CSV (`?equipmentId=`) |
| `GET` | `/api/v1/owner/inventory/{equipmentId}/movements/export` | Stream complete single-equipment movement ledger CSV |

## 7. Maintenance Lifecycle & Exports (Phase 4D–4F)

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/v1/owner/maintenance` | Open maintenance ticket (`OPEN`) & atomically isolate stock in `MAINTENANCE` (`201`) |
| `GET` | `/api/v1/owner/maintenance` | Search & filter paginated tickets (`?status=&equipmentId=&q=&page=0&size=20`) |
| `GET` | `/api/v1/owner/maintenance/summary` | Owner-wide status counts, active units, and INR spend breakdown |
| `GET` | `/api/v1/owner/maintenance/equipment/{equipmentId}` | Per-equipment maintenance history (paginated) |
| `GET` | `/api/v1/owner/maintenance/{id}` | Retrieve maintenance ticket details |
| `POST` | `/api/v1/owner/maintenance/{id}/start` | Transition `OPEN -> IN_PROGRESS`, record `startedAt` & optional INR estimate |
| `PATCH` | `/api/v1/owner/maintenance/{id}/progress` | Update progress notes, INR cost, or asset condition (`OPEN`/`IN_PROGRESS`) |
| `POST` | `/api/v1/owner/maintenance/{id}/complete` | Complete repair (`COMPLETED`), restore stock to `AVAILABLE`, record actual INR spend |
| `POST` | `/api/v1/owner/maintenance/{id}/retire` | Retire unrepairable unit (`RETIRED`), move stock to `RETIRED` |
| `POST` | `/api/v1/owner/maintenance/{id}/cancel` | Cancel eligible `OPEN` request (`CANCELLED`) & restore exact `sourceStatus` |
| `GET` | `/api/v1/owner/maintenance/export` | Stream filtered maintenance records CSV (`?status=&equipmentId=&q=`) |

## 8. Read-Only Booking Availability & Rental Quotation (Phase 5A)

Detailed lifecycle & sweep-line documentation: [BOOKING_ARCHITECTURE.md](BOOKING_ARCHITECTURE.md).

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/equipment/{id}/availability` | Public (active) / Owner (own inactive) | Computes date-based availability (`startDate` inclusive, `endDate` exclusive, `quantity`) using healthy physical stock (`available+reserved+issued`) minus `O(n log n)` sweep-line peak confirmed/issued demand |
| `GET` | `/api/v1/equipment/{id}/quote` | Public (active) / Owner (own inactive) | Computes authoritative server-side `INR` rental subtotal (`dailyRate * rentalDays * qty`), refundable deposit, and total estimated amount without mutating state or exposing PII |

## 9. Rental Booking Creation, Retrieval & Owner Queue (Phase 5B)

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/bookings` | Active `STUDENT` | Atomically creates `PENDING` `Booking` + `BookingItem`, server-side monetary snapshots (`INR`), unique immutable `PP-YYYYMMDD-XXXXXXXX` reference, active duplicate/concurrency lock protection (`409` on duplicate/insufficient capacity); keeps `EquipmentInventory` unchanged |
| `GET` | `/api/v1/bookings` | Active `STUDENT` | Lists caller's own bookings with optional `?status=&startDateFrom=&endDateTo=&q=&sort=newest\|startDateAsc\|startDateDesc&page=0&size=12` |
| `GET` | `/api/v1/bookings/{id}` | Booking `student` or verified `owner` | Fetches full booking detail with line items (`404` for unrelated users) |
| `GET` | `/api/v1/bookings/reference/{bookingReference}` | Booking `student` or verified `owner` | Fetches full booking detail by unique `bookingReference` (`404` for unrelated users) |
| `GET` | `/api/v1/owner/bookings` | Verified `OWNER` / `CLUB_ADMIN` | Lists owner's incoming bookings with `?status=&equipmentId=&startDateFrom=&endDateTo=&q=&sort=&page=0&size=12` |
| `GET` | `/api/v1/owner/bookings/summary` | Verified `OWNER` / `CLUB_ADMIN` | Returns status counts (`PENDING`, `CONFIRMED`, `ISSUED`, `RETURNED`, `CANCELLED`, `REJECTED`, `EXPIRED`), `INR` pending/active totals, and `capacityConflictCount` |

## 10. Booking Approval, Rejection, Cancellation & Scheduled Expiry (Phase 5C)

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/owner/bookings/{id}/approve` | Verified `OWNER` / `CLUB_ADMIN` (booking owner) | Atomically validates non-expired `PENDING` state, active listing, optional `@Version`, and fresh `READ_COMMITTED` sweep-line capacity under `PESSIMISTIC_WRITE` (`EquipmentListing -> EquipmentInventory -> Booking`) before transitioning `PENDING -> CONFIRMED` (`409` on duplicate confirm, expiry, stale version, or capacity conflict) |
| `POST` | `/api/v1/owner/bookings/{id}/reject` | Verified `OWNER` / `CLUB_ADMIN` (booking owner) | Transitions `PENDING -> REJECTED` with mandatory `reason` (`3..500` chars) visible to the student; preserves price snapshots and physical inventory |
| `POST` | `/api/v1/bookings/{id}/cancel` | Active `STUDENT` (booking student) | Idempotently cancels `PENDING` or pre-start `CONFIRMED` booking (`today < startDate` for `CONFIRMED`), releasing sweep-line date capacity without touching physical inventory; blocks self-cancellation once rental starts (`today >= startDate`) or for `ISSUED`/`RETURNED` |
| `POST` | `/api/v1/owner/bookings/{id}/cancel` | Verified `OWNER` / `CLUB_ADMIN` (booking owner) | Idempotently cancels `PENDING` or `CONFIRMED` booking prior to `ISSUED` pickup with mandatory owner `reason` (`Cancelled by owner: ...`) |
| `GET` | `/api/v1/owner/bookings/conflicts` | Verified `OWNER` / `CLUB_ADMIN` | Lists upcoming `CONFIRMED` reservations impacted by physical damage/maintenance stock drops (`workingCapacity < peakCommitted`) without silently cancelling them |
| `POST` | `/api/v1/admin/bookings/expire-pending` | `PLATFORM_ADMIN` | Manually triggers the concurrency-safe pending booking expiry sweep (`BookingExpiryService`) |

## 11. FIFO Waitlist Queue, In-App Notifications & Booking Conversion (Phase 5D)

Detailed FIFO & DSA guide: [WAITLIST_AND_DSA.md](WAITLIST_AND_DSA.md).

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/waitlist` | Active `STUDENT` | Joins FIFO queue (`WAITING`) for unavailable active equipment dates; rejects available windows (`400`), oversized qty (`400`), and active duplicates (`409`); returns `201` with `queuePosition` |
| `GET` | `/api/v1/waitlist` | Active `STUDENT` | Lists student's waitlist entries (`?status=&equipmentId=&startDateFrom=&endDateTo=&sort=fifo\|newest&page=0&size=12`) |
| `GET` | `/api/v1/waitlist/notifications` | Active `STUDENT` | Retrieves student's real in-app `NOTIFIED` availability opportunities (`?includeExpired=false`) with `remainingSeconds` and live quote estimate |
| `GET` | `/api/v1/waitlist/{id}` | Entry `student` or verified `owner` | Fetches single waitlist entry and live FIFO `queuePosition` (`404` for unrelated users) |
| `POST` | `/api/v1/waitlist/{id}/leave` (`DELETE /api/v1/waitlist/{id}`) | Active `STUDENT` (owner of entry) | Idempotently leaves active queue (`WAITING`/`NOTIFIED -> CANCELLED`); triggers `AFTER_COMMIT` promotion check if notified |
| `POST` | `/api/v1/waitlist/{id}/convert` | Active `STUDENT` (owner of entry) | Atomically converts valid `NOTIFIED` entry into `PENDING` `Booking` + `BookingItem` (`201 Created`) preserving price snapshots; rejects expired/unavailable slots (`409`) without false conversion |
| `GET` | `/api/v1/owner/waitlist` | Verified `OWNER` / `CLUB_ADMIN` | Lists equipment queue in FIFO `(joinedAt ASC, id ASC)` order without exposing private student email/phone |
| `GET` | `/api/v1/owner/waitlist/summary` | Verified `OWNER` / `CLUB_ADMIN` | Returns owner-wide status counts and per-equipment waitlist breakdown |
| `POST` | `/api/v1/admin/waitlist/reconcile` | `PLATFORM_ADMIN` | Manually triggers overdue waitlist expiry + strict FIFO promotion sweep (`WaitlistPromotionService`) |

## 12. Student Frontend Integration Pages (Phase 5E)

Detailed UI walkthrough: [STUDENT_BOOKING_UI.md](STUDENT_BOOKING_UI.md).

- **`/equipment.html?id={id}`** — Live date availability (`GET /api/v1/equipment/{id}/availability`) + authoritative quote (`GET /api/v1/equipment/{id}/quote`) + `POST /api/v1/bookings` / `POST /api/v1/waitlist`
- **`/my-bookings.html`** — Student KPI cards, filters, detail modal (`GET /api/v1/bookings/{id}`), cancellation (`POST /api/v1/bookings/{id}/cancel`)
- **`/my-waitlist.html`** — FIFO queue positions (`GET /api/v1/waitlist`), leave (`POST /api/v1/waitlist/{id}/leave`), convert (`POST /api/v1/waitlist/{id}/convert`)
- **`/notifications.html`** — Real in-app availability notifications (`GET /api/v1/waitlist/notifications`) + booking updates + navbar bell badge

## 13. Owner Booking, Calendar, Conflict Report & Waitlist Workspace (Phase 5F)

Detailed UI & workflow guide: [OWNER_BOOKING_UI.md](OWNER_BOOKING_UI.md).

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/owner/bookings/calendar` | Verified `OWNER` / `CLUB_ADMIN` | Retrieves complete overlapping `PENDING`, `CONFIRMED`, and `ISSUED` bookings inside `[from, to)` (`<= 62` days, defaults to current IST month) plus per-equipment working/damaged/maintenance capacity (`404` if non-owned `equipmentId`) |
| `GET` | `/api/v1/owner/bookings/conflict-report` | Verified `OWNER` / `CLUB_ADMIN` | Returns severity-classified conflict alerts distinguishing **`CONFIRMED_SHORTFALL`** (damage/maintenance/stock reduction impacting confirmed bookings) from **`PENDING_CAPACITY_BLOCK`** (overlapping reservations or capacity blocks on incoming pending requests) with cause codes (`DAMAGED_EQUIPMENT`, `UNDER_MAINTENANCE`, `OVERLAPPING_CONFIRMED`, `STOCK_REDUCTION`, `OVERDUE_ISSUED`, `INACTIVE_LISTING`, `INSUFFICIENT_CAPACITY`) |

- **`/owner-bookings.html`** — Owner KPI strip (`/summary`, `/waitlist/summary`, `/conflict-report`), conflict alerts panel, incoming request queue (`?q=&status=&equipmentId=&startDateFrom=&endDateTo=&sort=&page=&size=`), pre-approval availability verification modal (`GET /api/v1/equipment/{id}/availability` -> `POST /approve`), rejection (`POST /reject`), owner cancellation (`POST /cancel`), and interactive IST Reservation Calendar (`#calendar`)
- **`/owner-waitlist.html`** — Owner waitlist KPIs, per-listing breakdown (`GET /api/v1/owner/waitlist/summary`), and read-only FIFO queue entries (`GET /api/v1/owner/waitlist`)

## 14. QR-Based Equipment Handover, Issue, Return Inspection & Custody APIs (Phase 5G)

Detailed security & custody walkthrough: [QR_AND_CUSTODY_ARCHITECTURE.md](QR_AND_CUSTODY_ARCHITECTURE.md).

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/bookings/{id}/pickup-token` | Active `STUDENT` (booking student) | Generates cryptographically random single-use `PICKUP` token (`PPQR1...`), persists SHA-256 hash in `booking_handover_tokens`, revokes any prior active pickup token, returns `qrPngDataUrl` rendered locally via ZXing |
| `POST` | `/api/v1/bookings/{id}/return-token` | Active `STUDENT` (booking student) | Generates single-use `RETURN` QR token + local ZXing PNG for `ISSUED` rentals |
| `GET` | `/api/v1/bookings/{id}/custody` | Booking `student` or verified `owner` | Retrieves overdue status, tracking mode, token hint metadata (no raw secret token), assigned serialized assets, return inspection, and chronological `equipment_custody_events` |
| `GET` | `/api/v1/bookings/overdue-summary` | Active `STUDENT` | Returns student's current overdue `ISSUED` booking count (`endDate < today`) |
| `POST` | `/api/v1/owner/handover/verify-token` | Verified `OWNER` / `CLUB_ADMIN` | Read-only QR token verification preview (`404` cross-owner, `409` replayed); returns booking summary + eligible assets (`PICKUP`) or assigned assets (`RETURN`) without consuming token |
| `GET` | `/api/v1/owner/handover/workspace` | Verified `OWNER` / `CLUB_ADMIN` | Returns upcoming pickups, active issued custody, overdue rentals, recent completed handovers, and custody timeline |
| `GET` | `/api/v1/owner/handover/overdue` | Verified `OWNER` / `CLUB_ADMIN` | Returns owner's overdue `ISSUED` rentals with `daysOverdue` and assigned asset codes |
| `GET` | `/api/v1/owner/bookings/{id}/eligible-assets` | Verified `OWNER` / `CLUB_ADMIN` | Lists `AVAILABLE` serialized assets free of open assignments for this booking's equipment |
| `POST` | `/api/v1/owner/bookings/{id}/issue` | Verified `OWNER` / `CLUB_ADMIN` (booking owner) | Atomically validates pickup window & QR token, consumes token (`CONSUMED`), assigns physical assets, transitions stock `AVAILABLE -> ISSUED` (`MovementType.ISSUE`), and marks booking `ISSUED` (`409` duplicate/replay) |
| `POST` | `/api/v1/owner/bookings/{id}/return` | Verified `OWNER` / `CLUB_ADMIN` (booking owner) | Atomically consumes `RETURN` QR token, captures mandatory inspection (`GOOD`/`FAIR`/`DAMAGED`/`PARTIAL_DAMAGE`), restores good stock (`AVAILABLE`), moves damaged units to `MAINTENANCE`/`DAMAGED` with automatic `MaintenanceRecord` creation, logs `MovementType.RETURN`, marks booking `RETURNED`, and publishes `AFTER_COMMIT` waitlist reevaluation |

- **`/owner-handover.html`** — Camera QR scanner (`BarcodeDetector` + manual fallback), Step-2 verified pickup issue + asset selection, mandatory return inspection form, overdue alerts, and custody history

## 15. Smart Project Builder, DSA Budget Optimizer, COA Compatibility, Asset Tracking & Owner Analytics (Phases 6 & 7)

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/equipment/{id}/coa-specs` | Public / Optional User | Retrieves structured COA electrical/interface specs & optional DB purchase price reference (`missingSpecFields` explicitly listed, never fabricated) |
| `PUT` | `/api/v1/owner/equipment/{id}/coa-specs` | Verified `OWNER` / `CLUB_ADMIN` (listing owner) | Creates or updates structured `equipment_coa_specs` metadata for hardware compatibility & retail savings comparison |
| `GET` | `/api/v1/engineering/templates` | Public | Lists built-in deterministic robotics & IoT starter project templates |
| `POST` | `/api/v1/projects/generate` | Authenticated | Matches active catalog inventory & live date availability to BOM requirements, computes rent-vs-sourced-purchase totals, and previews COA compatibility |
| `POST` | `/api/v1/projects/optimize` | Authenticated | Runs **Multiple-Choice 0-1 Knapsack DP** and **Greedy value-per-rupee heuristic** over real catalog + live availability, comparing optimal utility, costs, runtime (µs), and complexity/quantization limits |
| `POST` | `/api/v1/projects/compatibility-check` | Authenticated | Evaluates logic voltage, supply range, communication buses (`I2C`, `SPI`, `UART`, `PWM`, `ANALOG`, `GPIO`), GPIO pin budget, current budget, motor-driver ratings & connectors (`COMPATIBLE`, `INCOMPATIBLE`, `INSUFFICIENT_INFO`) |
| `GET/POST/PUT/DELETE` | `/api/v1/projects`, `/api/v1/projects/{id}` | Active `STUDENT` (plan owner) | Persistent CRUD management for saved student project BOM plans (`project_plans` & `project_plan_items`) |
| `GET` | `/api/v1/owner/tracking/workspace` | Verified `OWNER` / `CLUB_ADMIN` | Unified custody holds, overdue units, per-equipment utilization, serialized asset ledger, and merged movement/custody timeline |
| `GET` | `/api/v1/owner/tracking/assets/{assetId}` | Verified `OWNER` / `CLUB_ADMIN` (asset owner) | Per-asset forensic rental custody history, inspection conditions, maintenance tickets, and movement log |
| `GET` | `/api/v1/owner/tracking/equipment/{equipmentId}` | Verified `OWNER` / `CLUB_ADMIN` (equipment owner) | Per-equipment tracking breakdown, serialized unit statuses, active holds, and maintenance cost rollup |
| `GET` | `/api/v1/owner/analytics/report` | Verified `OWNER` / `CLUB_ADMIN` | Runs `analytics/protopool_analytics.py` (Pandas/NumPy, with deterministic Java fallback) for category demand, estimated booking revenue vs deposits disclaimer, maintenance spend, waitlist backlog, verified-only student savings, and 4-week demand forecast (`INSUFFICIENT_DATA` guard when `< 4` weekly buckets or `< 3` bookings) |
| `GET` | `/api/v1/owner/analytics/export` | Verified `OWNER` / `CLUB_ADMIN` | Streams RFC-4180 formula-neutralized UTF-8 CSV report covering summary KPIs, category demand, equipment metrics, and forecast status |

- **`/project-builder.html`** — Deterministic Robotics/IoT BOM planner, live catalog match, rent-vs-buy comparison, saved plan management
- **`/budget-optimizer.html`** — Interactive Multiple-Choice 0-1 Knapsack DP vs Greedy comparison against live date availability
- **`/compatibility-checker.html`** — Rule-based COA electrical & bus checker with honest `INSUFFICIENT_INFO` callouts
- **`/asset-tracking.html`** — Unified owner custody, overdue monitoring, fleet utilization, and forensic asset trails
- **`/analytics.html`** — Owner demand charts, waitlist/maintenance analytics, 4-week NumPy forecast, and CSV export





