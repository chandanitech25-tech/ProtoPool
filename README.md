# ProtoPool — Robotics & Innovation Resource Sharing Platform

> **"Don't buy innovation. Share it."**

ProtoPool is a scalable peer-to-peer and institutional hardware-sharing platform enabling engineering students, colleges, laboratories, robotics clubs, and equipment owners to rent, borrow, share, and manage robotics components, sensors, microcontrollers, and prototyping instruments.

---

## Core Technology Stack

- **Frontend:** HTML5, CSS3, Vanilla JavaScript (ES Modules)
- **Backend:** Java 25 (LTS), Spring Boot 3.5.16, Spring MVC, Spring Security, Hibernate / Spring Data JPA, Bean Validation, Actuator
- **Database:** MySQL 8+ (with H2 MySQL-mode for isolated tests and optional local `dev` fallback)
- **Testing:** JUnit 5, Mockito, Spring MockMvc
- **Build & Tooling:** Maven Wrapper (`./mvnw`), Git
- **Planned Extensions:** DSA & COA compatibility/optimization engines (Java), Python demand forecasting (`analytics/`), optional C/C++ hardware integration (`hardware/`)

---

## Project Structure

```text
ProtoPool/
├── .env.example              # Environment variable template (never commit .env)
├── .gitignore
├── .java-version             # Project-level LTS JDK target (25)
├── README.md
├── analytics/                # Future Python demand forecasting module
├── hardware/                 # Optional future C/C++ hardware integration
├── database/
│   └── schema.sql            # Proposed MySQL database schema
├── docs/
│   ├── ARCHITECTURE.md       # Modular monolith architecture & CS pillars
│   ├── DATABASE_SCHEMA.md    # ER diagram & schema notes
│   ├── REQUIREMENTS.md       # Functional & non-functional requirements
│   └── ROADMAP.md            # 6-phase delivery plan
├── frontend/
│   ├── index.html
│   ├── favicon.svg
│   ├── css/styles.css
│   └── js/
│       ├── api.js
│       └── main.js
└── backend/
    ├── mvnw                  # Maven Wrapper (auto-selects Java 25 on macOS)
    ├── mvnw.cmd
    ├── pom.xml
    └── src/
        ├── main/java/com/protopool/
        │   ├── ProtoPoolApplication.java
        │   ├── common/       # ApiResponse<T> & GlobalExceptionHandler
        │   ├── config/       # SecurityConfig & WebConfig (CORS + static UI)
        │   └── health/       # HealthController, HealthService, DTOs
        ├── main/resources/
        │   ├── application.yml
        │   └── application-dev.yml
        └── test/             # JUnit 5 & Mockito unit/integration tests
```

---

## Java & Maven Compatibility Note

On macOS environments with multiple JDKs installed (e.g., Java 26/27 alongside Java 25 LTS), `backend/mvnw` pins `JAVA_HOME` at the **project level** to Java 25 LTS (via `/usr/libexec/java_home -v 25` when `JAVA_HOME` is unset) without modifying any global system Java settings.

---

## Setup & Running Locally

### 1. Configure Environment Variables (for MySQL Mode)

```bash
cp .env.example .env
# Edit .env with your local MySQL DB_USERNAME and DB_PASSWORD
```

Create the `protopool` database using [database/schema.sql](database/schema.sql) (or grant privileges so `createDatabaseIfNotExist=true` can initialize it).

### 2. Run Tests

```bash
cd backend
./mvnw test
```

### 3. Run the Application

**Option A — Quick Local Verification (`dev` profile, no MySQL credentials required):**

```bash
cd backend
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

**Option B — MySQL Mode (using `.env` environment variables):**

```bash
set -a && source .env && set +a
cd backend
./mvnw spring-boot:run
```

### 4. Access the Application

- **Web UI:** http://localhost:8080
- **Health Diagnostics API:** http://localhost:8080/api/v1/health
- **Ping Endpoint:** http://localhost:8080/api/v1/health/ping
- **Spring Actuator Health:** http://localhost:8080/actuator/health

---

## Documentation Index

- [Requirements](docs/REQUIREMENTS.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Database Schema](docs/DATABASE_SCHEMA.md)
- [Development Roadmap](docs/ROADMAP.md)
