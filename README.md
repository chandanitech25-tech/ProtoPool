# ProtoPool — Robotics & Innovation Resource Sharing Platform

> **"Don't buy innovation. Share it."**

ProtoPool is a scalable peer-to-peer and institutional hardware-sharing platform enabling engineering students, colleges, laboratories, robotics clubs, and equipment owners to list, discover, and manage robotics components, sensors, microcontrollers, and prototyping instruments.

---

## Core Technology Stack

- **Frontend:** HTML5, CSS3, Vanilla JavaScript (ES Modules)
- **Backend:** Java 25 (LTS), Spring Boot 3.5.16, Spring MVC, Spring Security, Hibernate / Spring Data JPA, Bean Validation, Actuator
- **Database:** MySQL 8+ (with H2 MySQL-mode for isolated tests and optional local `dev` fallback)
- **Testing:** JUnit 5, Mockito, Spring MockMvc, Playwright/Chrome regression, MySQL restart-persistence integration test, Python `unittest`
- **Build & Tooling:** Maven Wrapper (`./mvnw`), Git
- **Planned Extensions:** Concurrency-safe booking & QR issue/return (Phase 4), DSA & COA smart builder/compatibility engines (Phase 5), Python demand forecasting (`analytics/`, Phase 6), optional C/C++ hardware integration (`hardware/`)

---

## Project Structure

```text
ProtoPool/
├── .env.example              # Environment variable template (never commit .env)
├── .gitignore                # Excludes .env, target/, node_modules/, __pycache__/
├── .java-version             # Project-level LTS JDK target (25)
├── README.md
├── analytics/                # Future Python demand forecasting module
├── hardware/                 # Optional future C/C++ hardware integration
├── database/
│   ├── schema.sql            # Active Phase 2 MySQL baseline (users, verification_requests)
│   ├── check-schema.sql      # Non-destructive baseline schema check
│   ├── mysql-init.sql        # Least-privilege MySQL user provisioning blueprint
│   ├── setup_mysql.py        # Private MySQL setup & check helper
│   ├── test_setup_mysql.py   # Python unit tests for setup helper
│   ├── future-schema.sql     # Future Phases 4-6 blueprint
│   └── migrations/
│       └── V003__equipment_marketplace.sql  # Additive Phase 3 tables & 12 categories
├── docs/
│   ├── API.md                # REST API reference (Phases 1-3)
│   ├── ARCHITECTURE.md       # Modular monolith architecture & CS pillars
│   ├── DATABASE_SCHEMA.md    # ER diagram, MySQL guide & admin bootstrap
│   ├── REQUIREMENTS.md       # Functional & non-functional requirements
│   ├── ROADMAP.md            # 6-phase delivery plan
│   └── VIVA_GUIDE.md         # Academic concepts & viva Q&A
├── frontend/
│   ├── index.html            # Customer-facing robotics marketplace homepage
│   ├── marketplace.html      # Search, multi-filter, sort & pagination catalog
│   ├── equipment.html        # Listing details, specs, wishlist & upcoming booking note
│   ├── my-equipment.html     # Verified owner & club inventory management
│   ├── wishlist.html         # Authenticated personal saved equipment list
│   ├── login.html            # Sign in
│   ├── register.html         # Role-based registration (Student / Owner / Club)
│   ├── dashboard.html        # Role-specific workspace shell
│   ├── profile.html          # Account profile editor
│   ├── verification.html     # Owner & club verification workflow
│   ├── diagnostics.html      # Admin-only backend health console
│   ├── assets/               # Robotics hero, fallback & 9 illustrative sample WebPs
│   ├── css/                  # styles.css, workspace.css, catalog.css, owner-equipment.css
│   └── js/                   # ES modules: api.js, auth.js, main.js, catalog.js, etc.
└── backend/
    ├── mvnw                  # Maven Wrapper (auto-selects Java 25 on macOS)
    ├── mvnw.cmd
    ├── pom.xml
    └── src/
        ├── main/java/com/protopool/
        │   ├── common/       # ApiResponse<T>, exceptions & GlobalExceptionHandler
        │   ├── config/       # SecurityConfig (JWT cookies + CSRF + RBAC) & WebConfig
        │   ├── health/       # Public /health & admin-only /admin/diagnostics
        │   ├── auth/         # Registration, login, throttling, JWT & admin bootstrap
        │   ├── user/         # Profiles, verification requests & admin approval queue
        │   └── equipment/    # Categories, marketplace search, owner CRUD, images, wishlist, DemoEquipmentSeeder
        ├── main/resources/
        │   ├── application.yml
        │   ├── application-dev.yml
        │   └── db/marketplace-categories.sql
        └── test/             # JUnit 5, Mockito, MockMvc, Playwright browser & MySQL IT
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

### 3. Optional Demonstration Equipment Seeding (Disabled by Default)

To populate 9 clearly labelled demonstration listings (`sample = true`, `"Development sample · Illustrative image"`) under a dedicated `demo-robotics-club@protopool.local` custodian without affecting real user accounts:

```bash
cd backend
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev -Dspring-boot.run.arguments="--protopool.seed.demo-equipment=true"
```

### 4. MySQL Mode & Persistence Test

For MySQL provisioning, `.env` creation, Phase 3 migration (`V003__equipment_marketplace.sql`), one-time `PLATFORM_ADMIN` bootstrap, and `-Pmysql-smoke` verification, see [docs/DATABASE_SCHEMA.md](docs/DATABASE_SCHEMA.md).

---

## Application Endpoints & Pages

- **Marketplace Homepage:** `/`
- **Catalog & Filters:** `/marketplace.html`
- **Equipment Details:** `/equipment.html?id=<id>`
- **Owner Inventory:** `/my-equipment.html` (verified `OWNER` / `CLUB_ADMIN` only)
- **Wishlist:** `/wishlist.html` (authenticated)
- **Workspace & Auth:** `/login.html`, `/register.html`, `/dashboard.html`, `/profile.html`, `/verification.html`
- **Admin Diagnostics:** `/diagnostics.html` (`PLATFORM_ADMIN` only)
- **Public Health:** `/api/v1/health` · `/api/v1/health/ping` · `/actuator/health`

---

## Documentation Index

- [REST API Reference](docs/API.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Database Schema & MySQL Guide](docs/DATABASE_SCHEMA.md)
- [Requirements](docs/REQUIREMENTS.md)
- [Development Roadmap](docs/ROADMAP.md)
- [Academic Viva Guide (Hinglish + English)](docs/VIVA_GUIDE.md)
