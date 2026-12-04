# ProtoPool — System Architecture

## 1. Architectural Style: Modular Monolith

ProtoPool adopts a **Modular Monolith** built on Spring Boot 3.5 (Java 25 LTS) paired with a framework-free **HTML5 / CSS3 / Vanilla ES-Module JavaScript** frontend and **MySQL 8+**.

Why a Modular Monolith?
- **Startup velocity:** Single deployable JAR, zero distributed-systems tax in early validation.
- **Clean boundaries:** Strict domain package isolation (`auth`, `user`, `equipment`, `inventory`, and upcoming `booking`, `planner`, `analytics`) so high-traffic domains can evolve cleanly.
- **Strong CS fundamentals:** Demonstrates layered OOP, Spring Security filter chains, canonical lock ordering, optimistic & pessimistic concurrency control, normalized SQL relations, streaming CSV exports, and clean REST contracts.

```mermaid
flowchart TB
    Client["HTML5 / CSS3 / Vanilla JS Frontend (ES Modules)"]
    Security["Spring Security: HttpOnly JWT Filter + Cookie-to-Header CSRF + RBAC"]
    Controllers["Spring MVC REST Controllers (/api/v1/*)"]

    subgraph Monolith["ProtoPool Modular Monolith (Spring Boot)"]
        Common["common (ApiResponse, Domain Exceptions, GlobalExceptionHandler)"]
        Health["health (Public /health & Admin /admin/diagnostics)"]
        Auth["auth (Register/Login, BCrypt, JWT, LoginAttemptService, AdminBootstrapRunner)"]
        User["user (Profiles, VerificationRequests, Admin Vetting)"]
        Equipment["equipment (Categories, JPA Specifications Browse, Owner CRUD, LocalListingImages, Wishlist, Opt-in Seeders)"]
        Inventory["inventory (EquipmentInventory, Serialized Assets, Movements Ledger, MaintenanceService, CsvExportService)"]
        Future["Phases 5-7 Completed: booking (Rentals/QR/Waitlist) · engineering (BOM/DP/COA) · tracking · analytics"]
    end

    DB[("MySQL 8+ (InnoDB, utf8mb4)")]
    Images[("Local Sanitized JPEG Store (~/.protopool/equipment-images)")]
    PyAnalytics[("Python 3.9+ Pandas/NumPy Pipeline (analytics/protopool_analytics.py)")]

    Client -->|REST JSON + Cookies| Security --> Controllers --> Monolith
    Monolith -->|Spring Data JPA / Hibernate| DB
    Equipment -->|Validated Re-encoded JPEGs| Images
    Monolith -.->|Subprocess JSON + Fallback| PyAnalytics
```

## 2. Implemented Security & Concurrency Controls (Phases 1–4)

1. **Authentication & Session Transport:**
   - Passwords hashed with `BCryptPasswordEncoder`.
   - Short-lived HMAC-SHA256 JWT tokens stored inside `HttpOnly`, `SameSite=Lax` cookies (`protopool_access_token`).
   - Cookie-to-header CSRF protection (`CookieCsrfTokenRepository.withHttpOnlyFalse()` + `SpaCsrfTokenRequestHandler`) for browser mutations; explicit `Authorization: Bearer` headers remain supported for API/integration callers.
   - `LoginAttemptService` throttles repeated failed login attempts (`429 Too Many Requests`).
   - Public registration strictly blocks `PLATFORM_ADMIN` (`403 Forbidden`).

2. **Owner Authorization, Canonical Locking & Data Consistency:**
   - `/api/v1/owner/**` is guarded at three layers: Spring Security route matcher (`hasAnyRole('OWNER','CLUB_ADMIN')`), `@PreAuthorize` method security, and `UserService.requirePrivilegedVerifiedUser` (`AccountStatus.ACTIVE` + `VerificationStatus.VERIFIED`).
   - All mutations on an `equipmentId` acquire `LockModeType.PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) in one strict canonical hierarchy to eliminate AB-BA deadlocks:
     `EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord -> Booking -> BookingHandoverToken`
   - Optimistic `@Version` checks + `GlobalExceptionHandler` mappings convert stale edits, lock timeouts, and unique-constraint races into clean **HTTP `409 Conflict`** responses without leaking stack traces or SQL.
   - `CsvExportService` enforces owner isolation, bounded UTF-8 `StreamingResponseBody` output, and spreadsheet formula-injection neutralization.

3. **Safe Image Upload Pipeline:**
   - `LocalListingImages` inspects actual image decoders via `ImageIO` (accepts JPEG/PNG up to 4 MiB and 12 MP), redraws onto a fresh RGB buffer (stripping metadata/payloads), saves as UUID `.jpg`, and uses Spring `TransactionSynchronization` to delete orphaned files on commit or rollback.

## 3. Implemented Engineering, Tracking & Analytics Pillars (Phases 5–7)

- **Rental Booking Engine, FIFO Waitlist & QR Custody (Phase 5):** Date-interval `O(n log n)` sweep-line checks, `RESERVED`/`ISSUED` ledger transitions, FIFO waitlist auto-promotion, and SHA-256 single-use ZXing QR check-in/out condition inspection (`V005`, `V006`).
- **COA Hardware Compatibility Engine (`com.protopool.engineering.service.CompatibilityService`, Phase 6C):** Rule-based verification of logic levels (`3.3V` vs `5.0V`), power rail ranges, bus interfaces (`I2C`/`SPI`/`UART`/`PWM`/`ANALOG`), GPIO pin budgets, current draw limits, motor drivers, and connectors—explicitly reporting `INSUFFICIENT_INFO` when COA specs are absent.
- **DSA Smart Project Builder & Knapsack Budget Optimizer (`ProjectBuilderService`, `BudgetOptimizerService`, Phases 6A–6B):** Deterministic robotics/IoT templates, live catalog matching, and quantized **Multiple-Choice 0-1 Knapsack DP (`O(M * B_u * K)`)** benchmarked side-by-side against **Greedy heuristic (`O(N log N)`)** (`V007`).
- **Unified Asset Tracking & Python Pandas/NumPy Demand Forecasting (`OwnerTrackingService`, `OwnerAnalyticsService`, `analytics/protopool_analytics.py`, Phases 6D & 7):** Per-asset forensic timelines, estimated rental revenue vs refundable deposits accounting separation, verified-only student savings, and NumPy linear trend + 3-week moving average forecasting guarded by `INSUFFICIENT_DATA` thresholds.
