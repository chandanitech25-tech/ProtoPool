# ProtoPool — System Architecture

## 1. Architectural Style: Modular Monolith

ProtoPool adopts a **Modular Monolith** built on Spring Boot 3.5 (Java 25 LTS) paired with a clean, framework-free **HTML5 / CSS3 / Vanilla ES-Module JavaScript** frontend and **MySQL**.

Why a Modular Monolith?
- **Startup velocity:** Single deployable unit, zero distributed-systems tax in early validation.
- **Clean boundaries:** Strict domain package isolation (`auth`, `equipment`, `booking`, `planner`, `analytics`) so high-traffic domains (such as demand forecasting or booking) can be extracted later if scale demands.
- **Strong CS fundamentals:** Allows direct demonstration of OS concurrency primitives, DSA optimization engines, and COA hardware rules inside clean Java services.

```mermaid
flowchart TB
    Client["HTML5 / CSS3 / Vanilla JS Frontend (ES Modules)"]
    Security["Spring Security Stateless Filter Chain & CORS"]
    Controllers["Spring MVC REST Controllers (/api/v1/*)"]

    subgraph Monolith["ProtoPool Modular Monolith (Spring Boot)"]
        Common["common (ApiResponse, Exceptions)"]
        Health["health (Phase 1 Diagnostics)"]
        Auth["auth [Phase 2]"]
        Equipment["equipment [Phase 3]"]
        Booking["booking [Phase 4 - Concurrency & QR]"]
        Planner["planner [Phase 5 - DSA & COA Engine]"]
        Analytics["analytics [Phase 6 - BI]"]
    end

    DB[("MySQL 8+ (InnoDB)")]
    PyForecast["analytics/ Python Forecasting (Phase 6+)"]
    HwBridge["hardware/ C/C++ Optional Bridge (Future)"]

    Client -->|REST JSON| Security --> Controllers --> Monolith
    Monolith -->|Spring Data JPA / Hibernate| DB
    Analytics -.->|Read-only SQL / CSV Export| PyForecast
    Equipment -.->|Optional Serial/MQTT Telemetry| HwBridge
```

## 2. Core Technical Pillars

### A. OS Concurrency & Booking Integrity (Phase 4)
- **Problem:** Two students click "Book" on the last Raspberry Pi 5 for the same dates simultaneously.
- **Solution:** Transactional service boundary (`@Transactional`) combining interval overlap queries (`start_a <= end_b AND end_a >= start_b`) with JPA `PESSIMISTIC_WRITE` row locks on the target `equipment_items` record, plus `@Version` optimistic locking on bookings.

### B. COA-Based Hardware Compatibility Engine (Phase 5)
- Models electrical and computer-architecture constraints per component:
  - **Logic Voltage Level:** e.g., 3.3V (ESP32, STM32, Raspberry Pi) vs 5V (Arduino Uno) — flags level-shifter requirements.
  - **Current Budget:** Sums component draw ($I_{total}$) against microcontroller GPIO / regulator limits.
  - **Bus Interface Matching:** Verifies I2C address collisions, SPI chip-select availability, UART ports, and PWM channels.

### C. DSA-Driven Smart Project Builder & Budget Optimizer (Phase 5)
- **Interval Scheduling / Sweep-Line:** Computes peak availability windows across multi-component kits.
- **0/1 Knapsack / Branch-and-Bound Variant:** Selects optimal rentable component combinations under a student's budget constraint while satisfying mandatory functional roles.
- **Graph / Similarity Scoring:** Recommends compatible lower-cost or in-stock alternative components when a primary part is unavailable.
