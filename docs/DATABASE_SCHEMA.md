# ProtoPool database guide

ProtoPool mein Phase 2–5A ki **13 base tables** + Phase 5G (`V006__equipment_custody_and_qr.sql`) ki **4 custody tables** + Phase 6 (`V007__engineering_suite_and_specs.sql`) ki **3 engineering/COA tables** = **20 tables architecture** hai:
- **Phase 2 baseline ([schema.sql](../database/schema.sql)):** `users` aur `verification_requests`.
- **Phase 3 marketplace migration ([V003__equipment_marketplace.sql](../database/migrations/V003__equipment_marketplace.sql)):** `equipment_categories`, `equipment_listings`, `equipment_specifications`, aur `equipment_wishlist`.
- **Phase 4 inventory & maintenance migration ([V004__inventory_management.sql](../database/migrations/V004__inventory_management.sql)):** `equipment_inventory`, `equipment_assets`, `inventory_movements`, aur `maintenance_records`.
- **Phase 5A booking & FIFO waitlist migration ([V005__rental_bookings.sql](../database/migrations/V005__rental_bookings.sql)):** `bookings`, `booking_items`, aur `waitlist_queue` (`idx_waitlist_fifo (equipment_id, status, joined_at, id)` & `idx_waitlist_student (student_id, status, joined_at)`).
- **Phase 5G QR handover, asset assignment & return inspection migration ([V006__equipment_custody_and_qr.sql](../database/migrations/V006__equipment_custody_and_qr.sql)):** `booking_handover_tokens`, `booking_asset_assignments`, `booking_return_inspections`, aur `equipment_custody_events`.
- **Phase 6 Engineering & COA specs migration ([V007__engineering_suite_and_specs.sql](../database/migrations/V007__engineering_suite_and_specs.sql)):** `equipment_coa_specs`, `project_plans`, aur `project_plan_items`.
- **Combined DBA execution command (when migrating from Phase 5F 13-table MySQL to 20-table Phase 6/7):**
  `mysql -u root -p protopool < database/migrations/V006__equipment_custody_and_qr.sql && mysql -u root -p protopool < database/migrations/V007__engineering_suite_and_specs.sql`
  (Keep `protopool_app` DML-only with `SELECT, INSERT, UPDATE, DELETE` on `protopool.*`; never grant DDL to the application user.)

## Local MySQL setup

Java 25, Python 3, MySQL client aur local MySQL server chahiye. Server ko generated passwords support karne chahiye. Mac par project root se ye command chalaayein.

```bash
cd /Users/chandanichaurasiya/Desktop/ProtoPool
python3 database/setup_mysql.py
```

- Administrator password ek baar hidden terminal prompt mein enter karein. Helper har client connection ke liye private temporary directory mein mode-0600 options file use karta hai, phir usse remove karta hai. Secret command line ya SQL input mein nahi jaata.
- Helper `protopool` database aur Phase 2 tables initialize karta hai. Naye `protopool_app@localhost` account ka generated password aur ek random JWT signing key repo root ki Git-ignored `.env` mein save hote hain. Nayi file ka mode `0600` hai, yani sirf owner read/write kar sakta hai. Existing account ke liye existing app password ka private prompt mil sakta hai. Existing `.env` preserve hoti hai.
- Table creation repeatable hai. Setup keys, indexes, column definitions, storage engine aur collation check karta hai. Agar pehle se purani tables hain, discrepancy output par rukiye. Backup lekar reported differences ke liye reviewed migration apply karein, phir helper rerun karein. Pehle ke bootstrap se broad grants mile hon to database administrator ko unka review karna hoga.
- Fresh setup mein runtime account ko `users` aur `verification_requests` par `SELECT, INSERT, UPDATE` milte hain. Is workstation par pehle se `protopool.*` par `SELECT, INSERT, UPDATE, DELETE` configured hain. Helper existing database-scoped DML ko accept karta hai aur dono active tables par required operations check karta hai. Schema creation alag administrator operation hai. [Grants](../database/mysql-init.sql) · [Schema checks](../database/check-schema.sql)

Agar private configuration pehle se bani hai, read-only check chalaayein. Ye existing account, password aur data preserve karta hai.

```bash
python3 database/setup_mysql.py --check
python3 -m unittest discover -s database -p 'test_*.py'
```

Naya account banate waqt generated password MySQL XML response mein field name se read hota hai. Special characters shell-quoted form mein save hote hain. Existing account ke liye nayi environment file likhne se pehle helper login verify karta hai.

### Environment aur profiles

| Setting | ProtoPool mein kaam |
|---|---|
| `DB_URL` | Local MySQL port 3306 aur database `protopool`. Template UTC session aur encrypted JDBC transport request karta hai. |
| `DB_USERNAME`, `DB_PASSWORD` | Dedicated runtime user aur uska private password. |
| `JWT_SECRET` | Stable server-side signing key. Restarts mein wahi key use karein. |
| `SPRING_PROFILES_ACTIVE=mysql` | Base MySQL configuration aur Hibernate schema validation. |
| `dev` | Developer ke liye in-memory H2. JVM band hone par records reset hote hain. |
| `test` | JUnit ke liye H2 aur create/drop schema. Browser suite apna loopback-only dev JVM banati hai. |
| `COOKIE_SECURE` | Local HTTP par false. HTTPS environment mein true. |
| `PROTOPOOL_ADMIN_EMAIL`, `PROTOPOOL_ADMIN_PASSWORD` | Optional application administrator bootstrap. MySQL administrator se alag identity. |

Spring shell ki exported variables padhta hai. Helper ki locally generated file ko ek subshell mein load karke smoke test chalaayein.

```bash
(
  set -a
  source ./.env
  set +a
  cd backend
  ./mvnw -Pmysql-smoke verify
)
```

Ye opt-in check real MySQL par do uniquely named `smoke-…@example.test` accounts aur ek verification request banata hai. Pehle JDBC se database, account aur schema check hota hai. Phir packaged app random loopback port par start hoti hai. Test registration, profile update, request submission aur direct SQL reads karta hai. Apna JVM band karke naya JVM start karta hai, fresh login aur admin access denial check karta hai, aur rows dobara padhta hai. Test records database mein review ke liye rehte hain. Port 8080 ka server apni jagah chalta hai.

Interactive MySQL workspace bhi kholna ho aur port 8080 pe H2 chal raha ho, to root se alag port use karein.

```bash
(
  set -a
  source ./.env
  set +a
  cd backend
  "$(/usr/libexec/java_home -v 25)/bin/java" -jar target/protopool-backend-0.1.0-SNAPSHOT.jar --server.address=127.0.0.1 --server.port=8081
)
```

Is instance ka health check [localhost:8081/api/v1/health](http://localhost:8081/api/v1/health) hai. `data.database.engine` mein `MySQL`, `connected` mein `true` aur profile mein `mysql` dekhein. Is terminal mein Ctrl+C isi app ko stop karta hai.

### Security

Passwords, JWT secrets aur bootstrap inputs backend process tak rakhein. Real credentials ke saath Maven debug output ya shell tracing enable karne se secrets record ho sakte hain. Local template mein MySQL TLS required hai. Remote host ki identity verify karne ke liye trusted CA aur hostname verification configure karna alag deployment decision hai. [MySQL generated passwords](https://dev.mysql.com/doc/refman/8.4/en/password-management.html) · [Connector/J TLS modes](https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-security.html)

## Tables aur mappings

| Mapping | Database rule |
|---|---|
| `users.id`, `verification_requests.id` | Signed `BIGINT` auto-increment primary keys. Java mein `Long` aur identity generation. |
| `users.email` | Required, unique, baseline collation mein case-insensitive. Registration email normalize karti hai. |
| `verification_requests.user_id` | Required foreign key to applicant. Applicant delete hone par uski requests cascade hoti hain. |
| `verification_requests.reviewed_by_user_id`, `users.verified_by_user_id` | Optional foreign keys to reviewer. Reviewer delete hone par reference null hota hai. Role permission service/controller check karte hain. |
| Role aur status | Java enum ke naam `VARCHAR(32)` mein store hote hain. Enum order badalne se saved values ka matlab kaayam rehta hai. |
| Dates aur trust score | Java `Instant` ke liye MySQL `TIMESTAMP(6)`, UTC connection. Trust score `DECIMAL(4,2)`. |
| Indexes | Unique email login lookup ke liye. `(status, submitted_at)` review queue ke liye. `(user_id, submitted_at)` personal history ke liye. Role/verification aur account status ke lookup indexes bhi hain. |

```mermaid
erDiagram
    USERS ||--o{ VERIFICATION_REQUESTS : submits
    USERS o|--o{ VERIFICATION_REQUESTS : reviews
    USERS o|--o{ USERS : verifies
    USERS ||--o{ EQUIPMENT_LISTINGS : owns
    EQUIPMENT_CATEGORIES ||--o{ EQUIPMENT_LISTINGS : classifies
    EQUIPMENT_LISTINGS ||--o{ EQUIPMENT_SPECIFICATIONS : describes
    USERS ||--o{ EQUIPMENT_WISHLIST : saves
    EQUIPMENT_LISTINGS ||--o{ EQUIPMENT_WISHLIST : bookmarked_in
    EQUIPMENT_LISTINGS ||--|| EQUIPMENT_INVENTORY : tracks_stock
    EQUIPMENT_LISTINGS ||--o{ EQUIPMENT_ASSETS : serializes
    EQUIPMENT_LISTINGS ||--o{ INVENTORY_MOVEMENTS : audits
    EQUIPMENT_ASSETS o|--o{ INVENTORY_MOVEMENTS : movement_unit
    EQUIPMENT_LISTINGS ||--o{ MAINTENANCE_RECORDS : repairs
    EQUIPMENT_ASSETS o|--o{ MAINTENANCE_RECORDS : repaired_unit
```

### Phase 3 Marketplace Tables (`V003__equipment_marketplace.sql`)

| Table | Constraints & Indexes |
|---|---|
| `equipment_categories` | `PRIMARY KEY (id)`, `UNIQUE (name)` — 12 seeded robotics/prototyping categories (`INSERT ... WHERE NOT EXISTS`, no nested `SOURCE`). |
| `equipment_listings` | `FK (owner_id -> users.id)`, `FK (category_id -> equipment_categories.id)`, `CHECK` constraints (`quantity > 0`, `daily_rate >= 0`, `deposit >= 0`, `replacement_cost >= 0`, `condition_grade`, `status`), optimistic `version`, and indexes (`idx_listing_latest`, `idx_listing_price`, `idx_listing_category`, `idx_listing_owner`). |
| `equipment_specifications` | Composite `PRIMARY KEY (equipment_id, spec_key)`, `FK (equipment_id -> equipment_listings.id)` — normalized key-value specs. |
| `equipment_wishlist` | `PRIMARY KEY (id)`, `UNIQUE (user_id, equipment_id)`, `FK (user_id -> users.id)`, `FK (equipment_id -> equipment_listings.id)` — prevents duplicate wishlist rows. |

### Phase 4 Inventory & Maintenance Tables (`V004__inventory_management.sql`)

| Table | Constraints & Indexes |
|---|---|
| `equipment_inventory` | `PRIMARY KEY (equipment_id)` (1:1 shared PK FK to `equipment_listings`), `CHECK` constraints ensuring all 6 buckets (`available`, `reserved`, `issued`, `damaged`, `maintenance`, `retired`) & `low_stock_threshold >= 0`, `tracking_mode IN ('BULK','SERIALIZED','HYBRID')`, `@Version`, index `(available_quantity, low_stock_threshold)`. |
| `equipment_assets` | `PRIMARY KEY (id)`, `UNIQUE (asset_code)` (`uq_asset_code`), `FK (equipment_id)`, `status`/`condition_grade` checks, `@Version`, indexes `(equipment_id, status)` and `(serial_number)`. |
| `inventory_movements` | Append-only ledger (`PRIMARY KEY (id)`), `FK (equipment_id)`, nullable `FK (asset_id)`, `FK (performed_by_user_id)`, `movement_type`/`previous_status`/`new_status` checks, `available_after >= 0`, indexes `(equipment_id, created_at, id)` and `(performed_by_user_id, created_at)`. |
| `maintenance_records` | `PRIMARY KEY (id)`, `FK (equipment_id)`, nullable `FK (asset_id)`, `FK (reported_by_user_id)`, nullable `FK (completed_by_user_id)`, `CHECK` (`quantity > 0`, `source_status IN ('AVAILABLE','DAMAGED')`, `status`, `maintenance_cost IS NULL OR >= 0`), `@Version`, indexes `(equipment_id, status, reported_at)` and `(status, reported_at)`. |

### Phase 5G QR Handover & Custody Tables (`V006__equipment_custody_and_qr.sql`)

| Table | Constraints & Indexes |
|---|---|
| `booking_handover_tokens` | `PRIMARY KEY (id)`, `UNIQUE (token_hash)` (`VARCHAR(64)` SHA-256 hex), `FK (booking_id -> bookings.id)`, `FK (generated_for_user_id -> users.id)`, `purpose IN ('PICKUP','RETURN')`, `status IN ('ACTIVE','CONSUMED','REVOKED','EXPIRED')`, `@Version`, indexes `(booking_id, purpose, status)` & `(status, expires_at)`. |
| `booking_asset_assignments` | `PRIMARY KEY (id)`, `UNIQUE (booking_id, asset_id)`, `FK (booking_id)`, `FK (equipment_id)`, `FK (asset_id -> equipment_assets.id)`, `FK (assigned_by_user_id)`, `return_status IN ('AVAILABLE','DAMAGED','MAINTENANCE')`, `@Version`, indexes `(asset_id, returned_at)` & `(booking_id, returned_at)`. |
| `booking_return_inspections` | `PRIMARY KEY (id)`, `UNIQUE (booking_id)` (1 inspection per booking prevents duplicate returns), `FK (booking_id)`, `FK (equipment_id)`, nullable `FK (maintenance_record_id)`, `CHECK (good + damaged + maintenance = returned_quantity)`, condition & status checks. |
| `equipment_custody_events` | Append-only custody audit log (`PRIMARY KEY (id)`), `FK (booking_id)`, `FK (equipment_id)`, `FK (actor_user_id)`, `event_type` check (`PICKUP_TOKEN_GENERATED`, `RETURN_TOKEN_GENERATED`, `TOKEN_VERIFIED`, `EQUIPMENT_ISSUED`, `EQUIPMENT_RETURNED`, `RETURN_INSPECTION_DAMAGED`, `MAINTENANCE_AUTO_CREATED`). |

> Notice: `-Pmysql-smoke` executes both `MysqlPersistenceIT` (creates identifiable `smoke-...` accounts retained for inspection) and `MysqlConcurrencyIT` (creates & automatically cleans up isolated `smoke-conc-...` concurrency test rows after testing real InnoDB locking).

Browser form → authenticated controller → service transaction → Spring Data repository → Hibernate → JDBC connection → MySQL/InnoDB. Approval mein request ka decision aur applicant ka verification status ek transaction mein save hote hain. Browser ko public response DTO milta hai.

## Regression testing

Project root se ye commands chalaayein.

```bash
cd backend
./mvnw clean verify
./mvnw -Pbrowser clean verify
```

- Normal suite H2 par existing auth/health tests aur database constraints check karti hai. Direct SQL se duplicate email aur invalid applicant/reviewer references reject hone chahiye. Rollback test account aur initial application dono ko check karta hai.
- Browser profile ko Node 20+, npm aur installed Google Chrome chahiye. Alternate Chromium executable ke liye `CHROME_BIN` set karein. Maven pinned test-only dependencies install karta hai aur built JAR ke against independent browser sessions chalata hai. Har run mein fresh database aur generated credentials use hote hain. Expiry test short-lived session ko naturally expire hone deta hai.
- MySQL result sirf `-Pmysql-smoke verify` ki successful real-database run ke baad record karein.

## Viva ke liye

| Concept | ProtoPool se example |
|---|---|
| DBMS | MySQL woh software hai jo tables, permissions, constraints aur committed data manage karta hai. |
| JDBC | Java ka database interface. MySQL driver SQL aur result rows ko app tak le jaata hai. |
| Hibernate ORM | Java `User` object ke fields ko `users` table ki columns se map karta hai. |
| Spring Data JPA | Repository interfaces se entity save aur email lookup jaise operations milte hain. |
| Primary key | `users.id` ek account ki stable, unique pehchaan hai. |
| Foreign key | `verification_requests.user_id` ko kisi existing applicant ki ID honi chahiye. |
| Normalization | Account details ek jagah rehti hain. Multiple submissions applicant ki ID reference karti hain. |
| Transaction | Approval ke related writes saath commit hote hain. Failure par rollback database ko aadhi update se bachata hai. |
| Connection pooling | HikariCP JDBC connections reuse karta hai. Har API request ko naya database login kholne ka kharcha bachata hai. |
| Database indexing | Email index row lookup ko fast banata hai. Har extra index insert/update ka kuch cost bhi badhata hai. |
| Environment variables | Shell runtime par DB password aur JWT secret Java ko deti hai. Ek hi JAR alag settings se chal sakta hai. |
| Data persistence | MySQL mein committed account app restart ke baad bhi milta hai. Smoke test naye JVM se login aur SQL lookup karke isi property ko verify karta hai. |

## Phase 2E security review

Login BCrypt hash verify karta hai. Signed JWT ka expiry aur signature validate hota hai, phir backend database se account status aur current role load karta hai. Browser ko HttpOnly, SameSite=Lax authentication cookie milti hai. Cookie session ke writes mein CSRF header chahiye, including requests with an additional Authorization header. Bearer-only clients ki existing policy supported hai. Login throttling directly connected client address use karti hai. Trusted reverse proxy configuration deployment ke waqt review karein.

Platform Admin public registration se available nahi hai. Is workstation ke MySQL verification ke samay active Platform Admin count zero tha. Agar admin UI manually use karna hai, project root se macOS zsh mein ye one-time bootstrap chalaayein. Ek unused email aur unique password choose karein (kam se kam 8 characters, BCrypt ke liye adhiktam 72 bytes).

```zsh
(
  set -a
  source ./.env
  set +a
  read -rs 'PROTOPOOL_ADMIN_EMAIL?New admin email (hidden): '
  echo
  read -rs 'PROTOPOOL_ADMIN_PASSWORD?New admin password (hidden): '
  echo
  export PROTOPOOL_ADMIN_EMAIL PROTOPOOL_ADMIN_PASSWORD
  "$(/usr/libexec/java_home -v 25)/bin/java" -jar backend/target/protopool-backend-0.1.0-SNAPSHOT.jar \
    --spring.profiles.active=mysql --server.address=127.0.0.1 --server.port=0
)
```

Bootstrap confirmation ke baad isi temporary process ko Ctrl+C se band karein. Persistent app par [sign in](http://localhost:8081/login.html) karein. Existing email par bootstrap service account ka role ya password change nahi karti. Agar admin account already maujood hai, uske normal sign-in flow ka use karein.

### Verified local baseline

`./mvnw -Pbrowser,mysql-smoke clean verify` ne 20 Java unit/H2 tests, 5 headless Chrome scenarios aur 1 real MySQL restart integration test pass kiya. MySQL test mein student aur owner ki separate sessions, updated profile, pending request, direct SQL reads aur fresh JVM ke baad authorization verify hua. Three Python setup-helper regression tests bhi pass hue.

MySQL workspace [localhost:8081](http://localhost:8081) par hai. Health endpoint se profile, engine aur connectivity check karein. Inactivity ke baad aayi historical HikariCP clock-leap warning ka cause establish nahi hua. Is verification mein database reads, writes aur restart successful the. Agar active use mein warnings repeat hon aur saath mein connection timeouts bhi aayen, unke timestamps ko machine sleep/wake aur resource use se correlate karein.
