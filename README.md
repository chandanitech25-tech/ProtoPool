# ProtoPool — Robotics & Innovation Resource Sharing Platform

> **"Don't buy innovation. Share it."**

ProtoPool is a scalable peer-to-peer and institutional hardware-sharing platform enabling engineering students, colleges, laboratories, robotics clubs, and equipment owners to list, discover, and manage robotics components, sensors, microcontrollers, and prototyping instruments.

---

## Core Technology Stack

- **Frontend:** HTML5, CSS3, Vanilla JavaScript (ES Modules)
- **Backend:** Java 25 (LTS), Spring Boot 3.5.16, Spring MVC, Spring Security, Hibernate / Spring Data JPA, Bean Validation, Actuator
- **Database:** MySQL 8+ (with H2 MySQL-mode for isolated tests and optional local `dev` fallback)
- **Analytics & Data Science:** Python 3.9+, Pandas, NumPy (lightweight linear trend + 3-week moving average demand forecasting with deterministic Java fallback)
- **Testing:** JUnit 5, Mockito, Spring MockMvc, multithreaded `ExecutorService` / `CountDownLatch` concurrency suites, Playwright/Chrome E2E regression, MySQL persistence & InnoDB concurrency tests, Python `unittest`
- **Build & Tooling:** Maven Wrapper (`./mvnw`), Git
- **Completed Scope:** Phases 1–7 complete MVP — Identity & MySQL (Phases 1–2), Equipment Marketplace & Wishlist (Phase 3), Authoritative Inventory, Maintenance & Server CSV Exports (Phase 4), Rental Booking Engine, FIFO Waitlist, Reservation Calendar & Secure QR Custody Lifecycle (Phase 5), Smart Project Builder, Multiple-Choice 0-1 Knapsack DP vs Greedy Budget Optimizer, COA Hardware Compatibility Checker & Unified Asset Tracking (Phase 6), and Python Pandas/NumPy Owner Analytics & Demand Forecasting (Phase 7)

---

## Project Structure

```text
ProtoPool/
├── .env.example              # Environment variable template (never commit .env)
├── .gitignore                # Excludes .env, target/, node_modules/, __pycache__/
├── .java-version             # Project-level LTS JDK target (25)
├── README.md
├── analytics/                # Python Pandas/NumPy analytics & demand forecasting (`protopool_analytics.py`, `test_analytics.py`)
├── hardware/                 # Optional future C/C++ hardware integration
├── database/
│   ├── schema.sql            # Active Phase 2 MySQL baseline (users, verification_requests)
│   ├── check-schema.sql      # Non-destructive baseline schema check
│   ├── mysql-init.sql        # Least-privilege MySQL user provisioning blueprint
│   ├── setup_mysql.py        # Private MySQL setup & check helper
│   ├── test_setup_mysql.py   # Python unit tests for setup helper
│   ├── future-schema.sql     # Historical Phase 3-6 early design blueprint
│   └── migrations/
│       ├── V003__equipment_marketplace.sql       # Additive Phase 3 tables & 12 categories
│       ├── V004__inventory_management.sql        # Additive Phase 4 inventory, assets, movements & maintenance tables
│       ├── V005__rental_bookings.sql             # Additive Phase 5 rental bookings, items & FIFO waitlist tables
│       ├── V006__equipment_custody_and_qr.sql    # Additive Phase 5G QR tokens, asset assignments, inspections & custody log
│       └── V007__engineering_suite_and_specs.sql # Additive Phase 6 COA specs, saved project plans & plan BOM items
├── docs/
│   ├── API.md                # REST API reference (Phases 1–7)
│   ├── ARCHITECTURE.md       # Modular monolith architecture & locking hierarchy
│   ├── CONCURRENCY_AND_DSA.md# Phase 4C multithreading, InnoDB locking & Big-O guide
│   ├── DATABASE_SCHEMA.md    # ER diagram, 20-table MySQL guide & admin bootstrap
│   ├── DEPLOYMENT_AND_GITHUB.md # Render 512 MB Docker, Vercel Container, & safe GitHub guide
│   ├── FINAL_QA_REPORT.md    # Final bug audit, test results, security & deployment report
│   ├── INVENTORY_UI_AND_ACADEMIC_GUIDE.md # Phase 4E SaaS UI, XSS/CSV safety & viva notes
│   ├── MAINTENANCE.md        # Phase 4D repair lifecycle, INR cost & anti-bypass rules
│   ├── OWNER_BOOKING_UI.md   # Phase 5F owner booking, calendar, conflict & waitlist UI guide
│   ├── QR_AND_CUSTODY_ARCHITECTURE.md     # Phase 5G QR token security, custody & inspection guide
│   ├── REQUIREMENTS.md       # Functional & non-functional requirements
│   ├── ROADMAP.md            # Delivery plan (Phases 1–8 completed + Future Scope)
│   ├── STUDENT_BOOKING_UI.md # Phase 5E student booking, availability & waitlist UI guide
│   └── VIVA_GUIDE.md         # Academic concepts & viva Q&A
├── Dockerfile                # Multi-stage JDK 25 -> JRE 25 + Python container (512 MB tuned)
├── Dockerfile.vercel         # Multi-stage Vercel Container Function Dockerfile (PORT=80)
├── render.yaml               # Render Free Web Service Blueprint (Docker, /api/v1/health)
├── frontend/
│   ├── index.html            # Customer-facing robotics marketplace homepage
│   ├── marketplace.html      # Search, multi-filter, sort & pagination catalog
│   ├── equipment.html        # Listing details, live IST availability checker, quote & booking/waitlist
│   ├── project-builder.html  # Smart Project Builder (templates, custom BOM, rent-vs-buy, saved plans)
│   ├── budget-optimizer.html # DSA Multiple-Choice 0-1 Knapsack DP vs Greedy optimizer
│   ├── compatibility-checker.html # Rule-based COA hardware compatibility analyzer
│   ├── my-bookings.html      # Student rental bookings, QR pickup/return display, filters & cancellation modal
│   ├── my-waitlist.html      # Student FIFO waitlist queue, deadlines & conversion
│   ├── notifications.html    # Student waitlist availability alerts & booking updates
│   ├── owner-bookings.html   # Verified owner booking approvals, rejections, IST calendar & conflicts
│   ├── owner-handover.html   # Verified owner QR scanner, physical issue, return inspection & overdue tracking
│   ├── owner-waitlist.html   # Verified owner read-only FIFO waitlist demand & breakdown
│   ├── asset-tracking.html   # Unified fleet asset custody holds, overdue tracking & timeline
│   ├── analytics.html        # Owner revenue vs deposits summary, Pandas/NumPy forecasting & CSV export
│   ├── my-equipment.html     # Verified owner & club equipment CRUD
│   ├── inventory.html        # SaaS inventory dashboard (overview, stock, assets, timeline, CSV exports)
│   ├── maintenance.html      # Maintenance center (requests, repair lifecycle, INR spend & CSV export)
│   ├── wishlist.html         # Authenticated personal saved equipment list
│   ├── login.html            # Sign in
│   ├── register.html         # Role-based registration (Student / Owner / Club)
│   ├── dashboard.html        # Role-specific workspace shell
│   ├── profile.html          # Account profile editor
│   ├── verification.html     # Owner & club verification workflow
│   ├── diagnostics.html      # Admin-only backend health console
│   ├── assets/               # Robotics hero, fallback & 9 illustrative sample WebPs
│   ├── css/                  # styles.css, workspace.css, catalog.css, owner-equipment.css, inventory-workspace.css, booking.css, engineering.css
│   └── js/                   # ES modules for auth, workspace, catalog, inventory, maintenance, booking/QR, project builder, optimizer, COA, tracking & analytics
└── backend/
    ├── mvnw                  # Maven Wrapper (auto-selects Java 25 on macOS)
    ├── mvnw.cmd
    ├── pom.xml
    └── src/
        ├── main/java/com/protopool/
        │   ├── common/       # ApiResponse<T>, exceptions & GlobalExceptionHandler (400/401/403/404/409/429)
        │   ├── config/       # SecurityConfig (JWT cookies + CSRF + RBAC) & WebConfig
        │   ├── health/       # Public /health & admin-only /admin/diagnostics
        │   ├── auth/         # Registration, login, throttling, JWT & AdminBootstrapRunner
        │   ├── user/         # Profiles, verification requests & admin approval queue
        │   ├── equipment/    # Categories, marketplace browse, owner CRUD, LocalListingImages, DemoEquipmentSeeder, DemoWorkspaceSeeder
        │   ├── inventory/    # Authoritative inventory, serialized assets, movements, MaintenanceService, CsvExportService
        │   ├── booking/      # Sweep-line availability, quotations, bookings, FIFO waitlist & QR custody handover
        │   ├── engineering/  # Smart Project Builder, SlotMatchingSupport, Knapsack DP/Greedy Optimizer & COA CompatibilityService
        │   ├── tracking/     # Unified fleet custody holds & per-asset forensic timeline
        │   └── analytics/    # Owner revenue/deposit metrics, Pandas/NumPy forecast bridge & CSV export
        ├── main/resources/
        │   ├── application.yml
        │   ├── application-dev.yml
        │   └── db/marketplace-categories.sql
        └── test/             # JUnit 5, Mockito, MockMvc, Multithreaded Concurrency IT, Playwright & MySQL IT
```

---

## Java & Maven Compatibility Note

On macOS environments with multiple JDKs installed (e.g., Java 26/27 alongside Java 25 LTS), `backend/mvnw` pins `JAVA_HOME` at the **project level** to Java 25 LTS (via `/usr/libexec/java_home -v 25` when `JAVA_HOME` is unset) without modifying any global system Java settings.

---

## Setup, Verification & Running Locally

### 1. Run Automated Verification Suites

```bash
# Unit + Spring MockMvc integration tests + executable JAR build (H2 MySQL-mode)
cd backend
./mvnw clean verify

# Full Java suite + headless Chrome Playwright regression suite (requires Node 20+, npm, Chrome)
./mvnw -Pbrowser clean verify

# Python setup-helper tests (from repo root)
cd ..
python3 -m unittest discover -s database -p "test_*.py" -v
```

### 2. Run in Local `dev` Mode (In-Memory H2)

```bash
cd backend
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

### 3. Optional Demonstration Seeding (Disabled by Default)

Both demo seeders are disabled in normal runs and never embed passwords in source code:

1. **Marketplace Demo Catalog (`protopool.seed.demo-equipment=true`):** populates 21 clearly labelled robotics/IoT/electronics listings (`sample = true`) with COA electrical specs across categories under the verified demo club admin account (`demo-robotics-club@protopool.local`, using `PROTOPOOL_DEMO_PASSWORD` if supplied in env, or a random secret otherwise).
2. **Full Isolated Showcase (`protopool.seed.demo-workspace=true`):** populates isolated demo student (`demo-student@protopool.local`) and verified owner (`demo-owner@protopool.local`), 3 sample listings with COA specs, serialized assets, low-stock alerts, maintenance tickets (`OPEN`, `IN_PROGRESS`, `COMPLETED`), movement history, 5 multi-week bookings (`RETURNED` + `CONFIRMED`) + 1 waitlist entry for live analytics forecasting, and 1 saved Student Project Plan (using `PROTOPOOL_DEMO_PASSWORD` if supplied privately in your shell, or random ephemeral passwords otherwise).

```bash
cd backend
# Isolated investor showcase on http://127.0.0.1:8090 in in-memory H2 dev mode (zero impact on MySQL production records)
PROTOPOOL_DEMO_PASSWORD='<your-local-demo-pass>' \
PROTOPOOL_ADMIN_EMAIL='demo-admin@protopool.local' \
PROTOPOOL_ADMIN_PASSWORD='<your-local-admin-pass>' \
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev \
  -Dspring-boot.run.arguments="--server.address=127.0.0.1 --server.port=8090 --protopool.seed.demo-equipment=true --protopool.seed.demo-workspace=true"
```

### 4. Platform Admin Bootstrap & MySQL Persistence

`AdminBootstrapRunner` runs once on startup ONLY when `PROTOPOOL_ADMIN_EMAIL` and `PROTOPOOL_ADMIN_PASSWORD` (>= 8 chars) are provided in your private process environment; otherwise bootstrap is safely skipped. No manual SQL user insert is required once those env vars are set on first boot.
For MySQL provisioning, `.env` creation, Phase 3 & Phase 4 migrations (`V003`, `V004`), and `-Pmysql-smoke` verification, see [docs/DATABASE_SCHEMA.md](docs/DATABASE_SCHEMA.md).

---

## Application Endpoints & Pages

- **Marketplace Homepage:** `/`
- **Catalog & Filters:** `/marketplace.html`
- **Equipment Details:** `/equipment.html?id=<id>`
- **Student Engineering Suite:** `/project-builder.html`, `/budget-optimizer.html`, `/compatibility-checker.html`
- **Owner Listings CRUD:** `/my-equipment.html` (verified `OWNER` / `CLUB_ADMIN` only)
- **Inventory SaaS Workspace:** `/inventory.html#overview` (`#stock`, `#assets`, `#movements`, `#reports` — verified `OWNER` / `CLUB_ADMIN` only)
- **Maintenance & QR Handover:** `/maintenance.html`, `/owner-bookings.html`, `/owner-handover.html`, `/owner-waitlist.html` (verified `OWNER` / `CLUB_ADMIN` only)
- **Asset Tracking & Analytics:** `/asset-tracking.html`, `/analytics.html` (verified `OWNER` / `CLUB_ADMIN` only)
- **Wishlist:** `/wishlist.html` (authenticated)
- **Workspace & Auth:** `/login.html`, `/register.html`, `/dashboard.html`, `/profile.html`, `/verification.html`
- **Admin Diagnostics:** `/diagnostics.html` (`PLATFORM_ADMIN` only)
- **Public Health:** `/api/v1/health` · `/api/v1/health/ping` · `/actuator/health`

---

## Feature Completion Checklist & Future Scope

- **Completed MVP (Phases 1–8):** Identity, JWT/CSRF & MySQL baseline; Equipment Marketplace & Wishlist; Authoritative Inventory, Serialized Assets & Maintenance Lifecycle; Rental Bookings, IST Calendar, FIFO Waitlist & ZXing QR Custody Inspection; Smart Project Builder, Multiple-Choice 0-1 Knapsack DP vs Greedy Optimizer & COA Hardware Compatibility Checker; Unified Asset Tracking; Python Pandas/NumPy Owner Analytics & Demand Forecasting; Final QA, shared-cookie session safety & Render/Vercel container readiness.
- **Explicit Future Scope (Not Simulated):** Live payment gateway settlement (UPI/Razorpay/Stripe), automated deposit refund disbursement, hardware damage insurance underwriting, and persistent cloud object storage (S3/Blob) for owner-uploaded listing photos.

---

## Documentation Index

- [Deployment & GitHub Guide](docs/DEPLOYMENT_AND_GITHUB.md)
- [Final QA Report](docs/FINAL_QA_REPORT.md)
- [Roadmap](docs/ROADMAP.md)
- [REST API Reference](docs/API.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Concurrency & DSA Analysis](docs/CONCURRENCY_AND_DSA.md)
- [Database Schema & MySQL Guide](docs/DATABASE_SCHEMA.md)
- [Inventory UI & Academic Concepts](docs/INVENTORY_UI_AND_ACADEMIC_GUIDE.md)
- [Maintenance Management Guide](docs/MAINTENANCE.md)
- [Requirements](docs/REQUIREMENTS.md)
- [Development Roadmap](docs/ROADMAP.md)
- [Production Deployment & GitHub Guide](docs/DEPLOYMENT_AND_GITHUB.md)
- [Academic Viva Guide (Hinglish + English)](docs/VIVA_GUIDE.md)
