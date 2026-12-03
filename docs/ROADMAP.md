# ProtoPool — Development Roadmap

## Phase 1: Foundation & Architecture (Completed)
- Verify environment (Java 25 LTS, Maven, MySQL, Python, Git).
- Establish project-level Java 25 + Maven Wrapper compatibility.
- Initialize Spring Boot 3.5 modular monolith (`common`, `config`, `health`).
- Configure MySQL connection via environment variables + optional `dev` fallback profile.
- Build responsive HTML5/CSS3/Vanilla JS landing & live diagnostics console.
- Implement `/api/v1/health` and `/api/v1/health/ping` and verify frontend-to-backend integration.
- Write foundational JUnit 5 & MockMvc tests and full architectural documentation.

## Phase 2: Identity, Verification & Security
- Implement `users` entity, repository, and DTOs.
- Build registration & login endpoints with BCrypt hashing and JJWT bearer token issuance/validation.
- Implement RBAC for `STUDENT`, `OWNER`, `CLUB_ADMIN`, and `PLATFORM_ADMIN`.
- Add owner/college verification workflow and admin approval endpoints.
- Build clean Sign In / Register / Profile UI views.

## Phase 3: Marketplace, Inventory & Search
- Implement `equipment_items` and `condition_logs` modules.
- Build owner/club CRUD inventory management with unique SKU & QR token generation.
- Implement multi-criteria search & filtering (category, daily rate, campus location, availability, condition).
- Build interactive Marketplace catalog and Inventory Manager UI pages.

## Phase 4: Booking Engine, Concurrency & QR Tracking
- Build availability calendar API using interval-overlap detection.
- Implement concurrency-safe reservation service (transactional row locking + optimistic version checks).
- Add FIFO / priority waiting-list queue with automatic promotion notifications on cancellation.
- Implement QR-based issue & return verification with mandatory condition inspection logging.
- Add concurrent booking stress tests (multi-threaded JUnit tests proving zero double-bookings).

## Phase 5: Intelligent Engineering Suite (DSA & COA)
- Add `equipment_specs` COA metadata (voltage, current, buses, architecture).
- Build **Hardware Compatibility Checker** (flags voltage mismatches, current overloads, bus conflicts).
- Build **Smart Project Builder** & **Budget Optimizer** (knapsack/constraint-satisfaction optimizer).
- Build **Alternative Component Recommender** (graph/attribute similarity ranking).

## Phase 6: Dashboards, Analytics & Forecasting
- Build dedicated Student, Owner, and Admin dashboards.
- Implement startup KPIs: utilization rate, idle-asset recovery, revenue, and damage incidence.
- Integrate `analytics/` Python forecasting pipeline (Prophet / scikit-learn / statsmodels) once sufficient booking history exists.
