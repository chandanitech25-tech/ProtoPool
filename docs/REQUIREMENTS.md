# ProtoPool — Product & Engineering Requirements

## 1. Vision & Tagline
- **Product:** ProtoPool — Robotics & Innovation Resource Sharing Platform
- **Tagline:** *"Don't buy innovation. Share it."*

## 2. Target User Personas
1. **Engineering Students:** Need affordable short-term access to microcontrollers, sensors, actuators, and lab instruments for coursework, hackathons, and capstone builds.
2. **Verified Individual Equipment Owners:** Hobbyists, alumni, and makers monetizing idle components safely.
3. **Colleges, Laboratories & Robotics Clubs:** Institutional custodians managing shared inventory, student checkouts, and accountability.
4. **Platform Administrators:** Verify owners/institutions, monitor disputes, and review platform KPIs.

## 3. Functional Requirements (All 20 Core Features)

| ID | Feature | Target Phase |
|---|---|---|
| FR-01 | Student registration & authentication (JWT) | Phase 2 |
| FR-02 | Verified equipment owner accounts | Phase 2 |
| FR-03 | College & robotics club institutional accounts | Phase 2 |
| FR-04 | Equipment rental marketplace | Phase 3 |
| FR-05 | Advanced multi-criteria search & filtering | Phase 3 |
| FR-06 | Owner/Club inventory management | Phase 3 |
| FR-07 | Rental booking & availability calendar | Phase 4 |
| FR-08 | Concurrent booking conflict prevention | Phase 4 |
| FR-09 | Smart Project Builder (BOM planner) | Phase 5 |
| FR-10 | COA-based Hardware Compatibility Checker | Phase 5 |
| FR-11 | DSA-based Budget Optimizer | Phase 5 |
| FR-12 | Alternative component recommendations | Phase 5 |
| FR-13 | QR-based equipment issue & return | Phase 4 |
| FR-14 | Equipment condition tracking & audit logs | Phase 3–4 |
| FR-15 | Waiting-list management (queue + notification) | Phase 4 |
| FR-16 | Student dashboard | Phase 6 |
| FR-17 | Owner dashboard | Phase 6 |
| FR-18 | Admin dashboard | Phase 6 |
| FR-19 | Business & utilization analytics | Phase 6 |
| FR-20 | Python-based demand forecasting (data-ready stage) | Phase 6+ |

## 4. Non-Functional Requirements
- **Security:** Stateless JWT auth (Phase 2+), BCrypt password hashing, strict RBAC, parameterized JPA queries, environment-variable secret management.
- **Concurrency & Data Integrity:** Booking overlap checks protected by database row-level (`PESSIMISTIC_WRITE`) / optimistic locking and transactional isolation to prevent double-booking under race conditions.
- **Performance:** Lightweight Vanilla JS ES modules, zero heavy frontend framework bundle overhead, indexed MySQL queries.
- **Accessibility & UX:** WCAG-conscious contrast (`#0F172A`, `#10B981`, `#F8FAFC`, `#64748B`), keyboard focus states, semantic landmarks, responsive mobile-first layouts.
- **Maintainability:** Modular monolithic package boundaries with clear separation of controller, service, repository, and DTO layers.
