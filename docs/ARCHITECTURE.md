# ProtoPool — System Architecture

## 1. Architectural Style: Modular Monolith

ProtoPool adopts a **Modular Monolith** built on Spring Boot 3.5 (Java 25 LTS) paired with a framework-free **HTML5 / CSS3 / Vanilla ES-Module JavaScript** frontend and **MySQL 8+**.

Why a Modular Monolith?
- **Startup velocity:** Single deployable JAR, zero distributed-systems tax in early validation.
- **Clean boundaries:** Strict domain package isolation (`auth`, `user`, `equipment`, and upcoming `booking`, `planner`, `analytics`) so high-traffic domains can evolve cleanly.
- **Strong CS fundamentals:** Demonstrates layered OOP, Spring Security filter chains, optimistic & pessimistic concurrency control, normalized SQL relations, and clean REST contracts.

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
        Equipment["equipment (Categories, JPA Specifications Browse, Owner CRUD, LocalListingImages, Wishlist, Opt-in DemoEquipmentSeeder)"]
        Future["Phases 4-6: booking (Concurrency/QR) · planner (DSA/COA) · analytics"]
    end

    DB[("MySQL 8+ (InnoDB, utf8mb4)")]
    Images[("Local Sanitized JPEG Store (~/.protopool/equipment-images)")]

    Client -->|REST JSON + Cookies| Security --> Controllers --> Monolith
    Monolith -->|Spring Data JPA / Hibernate| DB
    Equipment -->|Validated Re-encoded JPEGs| Images
```

## 2. Implemented Security & Concurrency Controls (Phases 1–3)

1. **Authentication & Session Transport:**
   - Passwords hashed with `BCryptPasswordEncoder`.
   - Short-lived HMAC-SHA256 JWT tokens stored inside `HttpOnly`, `SameSite=Lax` cookies (`protopool_access_token`).
   - Cookie-to-header CSRF protection (`CookieCsrfTokenRepository.withHttpOnlyFalse()` + `SpaCsrfTokenRequestHandler`) for browser mutations; explicit `Authorization: Bearer` headers remain supported for API/integration callers.
   - `LoginAttemptService` throttles repeated failed login attempts (`429 Too Many Requests`).
   - Public registration strictly blocks `PLATFORM_ADMIN` (`403 Forbidden`).

2. **Owner Authorization & Cross-Owner Isolation:**
   - `/api/v1/owner/**` is guarded at three layers: Spring Security route matcher (`hasAnyRole('OWNER','CLUB_ADMIN')`), `@PreAuthorize` method security, and `EquipmentService.publisher(...)` checking `AccountStatus.ACTIVE` + `VerificationStatus.VERIFIED`.
   - `Listings.forOwnerUpdate(id, ownerId)` uses `LockModeType.PESSIMISTIC_WRITE` scoped by `owner.id` alongside `@Version` optimistic locking (`409 Conflict` on stale edits, `404 Not Found` if another owner probes an ID).

3. **Safe Image Upload Pipeline:**
   - `LocalListingImages` inspects actual image decoders via `ImageIO` (accepts JPEG/PNG up to 4 MiB and 12 MP), redraws onto a fresh RGB buffer (stripping metadata/payloads), saves as UUID `.jpg`, and uses Spring `TransactionSynchronization` to delete orphaned files on commit or rollback.

## 3. Upcoming Technical Pillars (Phases 4–6)

- **OS Concurrency & Booking Integrity (Phase 4):** Interval overlap queries + `PESSIMISTIC_WRITE` row locks + QR issue/return verification.
- **COA Hardware Compatibility Engine (Phase 5):** Logic voltage, current budget, and bus interface matching (I2C/SPI/UART/PWM).
- **DSA Smart Project Builder & Budget Optimizer (Phase 5):** Knapsack/constraint optimization and compatible component recommendations.
- **Python Demand Forecasting (Phase 6):** Offline time-series forecasting in `analytics/` once sufficient rental history exists.
