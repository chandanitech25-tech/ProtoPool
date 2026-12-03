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
- Implement verified owner/club inventory management (`/api/v1/owner/equipment/**`) with `@Version` optimistic locking, cross-owner isolation, and sanitized image upload (`LocalListingImages`).
- Build customer-facing homepage (`index.html`), `marketplace.html`, `equipment.html`, `my-equipment.html`, `wishlist.html`, optimized `.webp` sample/fallback assets, and opt-in `DemoEquipmentSeeder`.
- Verify all 25+ Java tests, 7 Playwright Chrome tests, MySQL restart-persistence test, and Python tests.

## Phase 4: Booking Engine, Concurrency & QR Tracking (Next)
- Build availability calendar API using interval-overlap detection.
- Implement concurrency-safe reservation service (transactional row locking + optimistic version checks).
- Add FIFO / priority waiting-list queue with automatic promotion notifications on cancellation.
- Implement QR-based issue & return verification with mandatory condition inspection logging.
- Add multi-threaded concurrent booking stress tests proving zero double-bookings.

## Phase 5: Intelligent Engineering Suite (DSA & COA)
- Add `equipment_specs` COA metadata (voltage, current, buses, architecture).
- Build **Hardware Compatibility Checker** (flags voltage mismatches, current overloads, bus conflicts).
- Build **Smart Project Builder** & **Budget Optimizer** (knapsack/constraint-satisfaction optimizer).
- Build **Alternative Component Recommender** (graph/attribute similarity ranking).

## Phase 6: Dashboards, Analytics & Forecasting
- Build dedicated Student, Owner, and Admin analytics views.
- Implement startup KPIs: utilization rate, idle-asset recovery, revenue, and damage incidence.
- Integrate `analytics/` Python forecasting pipeline once sufficient booking history exists.
