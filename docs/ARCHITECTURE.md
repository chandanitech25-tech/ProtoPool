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
        Future["Phases 5-7: booking (Rentals/QR) · planner (DSA/COA) · analytics"]
    end

    DB[("MySQL 8+ (InnoDB, utf8mb4)")]
    Images[("Local Sanitized JPEG Store (~/.protopool/equipment-images)")]

    Client -->|REST JSON + Cookies| Security --> Controllers --> Monolith
    Monolith -->|Spring Data JPA / Hibernate| DB
    Equipment -->|Validated Re-encoded JPEGs| Images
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

## 3. Upcoming Technical Pillars (Phases 5–7)

- **Rental Booking Engine & QR Tracking (Phase 5):** Date-interval overlap checks, `RESERVED`/`ISSUED` ledger transitions, FIFO waitlist, and QR check-in/out condition inspection.
- **COA Hardware Compatibility Engine (Phase 6):** Logic voltage, current budget, and bus interface matching (I2C/SPI/UART/PWM).
- **DSA Smart Project Builder & Budget Optimizer (Phase 6):** Knapsack/constraint optimization and compatible component recommendations.
- **Python Demand Forecasting (Phase 7):** Offline time-series forecasting in `analytics/` once sufficient rental history exists.
