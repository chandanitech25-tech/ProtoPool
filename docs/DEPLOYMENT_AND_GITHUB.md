# ProtoPool Production Deployment & Safe GitHub Guide

## 1. Pre-Push Security Verification (Run Before Pushing Anywhere)
Never commit `.env`, database credentials, JWT secrets, private keys, or build caches (`target/`, `node_modules/`, `.venv/`).
Run these read-only checks from repository root before pushing:
```bash
git status --short
git grep -nE "JWT_SECRET|DB_PASSWORD|PROTOPOOL_ADMIN_PASSWORD" -- ':!.env.example' ':!docs/' ':!*Test.java' ':!*IT.java'
```
Verify `.gitignore` keeps `.env`, `.env.*`, `*.jar`, `backend/target/`, `*.key`, and `__pycache__/` excluded.

---

## 2. Safe GitHub Remote Setup & Push Workflow
Once you approve pushing your local checkpoints to GitHub:
```bash
# Inspect commit history first
git log --oneline -n 10

# Add your GitHub repository remote (replace with your URL)
git remote add origin https://github.com/<your-username>/ProtoPool.git

# Verify tracked files contain no .env or secrets
git ls-files | grep -E '\.env$|target/' || echo "Clean tracked tree"

# Push verified main branch
git push -u origin main
```

---

## 3. Production Environment Configuration
Copy `.env.example` into private production secrets / PaaS environment variables (never commit `.env`):

| Variable | Recommended Production Value |
|---|---|
| `SERVER_PORT` | `8080` (or platform `$PORT`) |
| `SPRING_PROFILES_ACTIVE` | `mysql` |
| `DB_URL` | `jdbc:mysql://<host>:3306/protopool?sslMode=REQUIRED&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true` |
| `DB_USERNAME` | `protopool_app` (DML-only: `SELECT, INSERT, UPDATE, DELETE` on `protopool.*`; no DDL) |
| `DB_PASSWORD` | Strong random DB password |
| `JWT_SECRET` | `openssl rand -base64 48` (>= 32 bytes HMAC key) |
| `COOKIE_SECURE` | `true` behind HTTPS reverse proxy / load balancer |
| `CORS_ALLOWED_ORIGINS` | Exact HTTPS production origin(s), e.g. `https://protopool.example.com` |
| `PROTOPOOL_SEED_DEMO_EQUIPMENT` | `false` (keep disabled in real production) |
| `PROTOPOOL_SEED_DEMO_WORKSPACE` | `false` (enable only in isolated demo environments) |
| `PROTOPOOL_ANALYTICS_PYTHON_ENABLED` | `true` (`python3` + `pandas` + `numpy`; automatic Java fallback if absent) |

---

## 4. Production Database Initialization Order (MySQL 8+)
Run once as MySQL DBA (`root` or schema admin) before starting the application with `--spring.jpa.hibernate.ddl-auto=validate`:
```bash
mysql -h <host> -u <dba_user> -p < database/schema.sql
mysql -h <host> -u <dba_user> -p protopool < database/migrations/V003__equipment_marketplace.sql
mysql -h <host> -u <dba_user> -p protopool < database/migrations/V004__inventory_management.sql
mysql -h <host> -u <dba_user> -p protopool < database/migrations/V005__rental_bookings.sql
mysql -h <host> -u <dba_user> -p protopool < database/migrations/V006__equipment_custody_and_qr.sql
mysql -h <host> -u <dba_user> -p protopool < database/migrations/V007__engineering_suite_and_specs.sql
```
Grant only DML privileges to `protopool_app`:
```sql
GRANT SELECT, INSERT, UPDATE, DELETE ON protopool.* TO 'protopool_app'@'%';
```

---

## 5. Build & Run Production Container / JAR

### Docker Build & Run
```bash
docker build -t protopool:latest .
docker run -d --name protopool -p 8080:8080 --env-file /path/to/prod.env protopool:latest
```

### Direct Executable JAR Run
```bash
cd backend
./mvnw clean package -DskipTests
cd ..
set -a && source .env && set +a
java -jar backend/target/protopool-backend-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=mysql --spring.jpa.hibernate.ddl-auto=validate
```

### Health & Smoke Checks
- `GET /api/v1/health` -> HTTP `200`, `"status": "UP"`, `"connected": true`
- `GET /api/v1/bookings` (unauthenticated) -> HTTP `401`
- Reverse Proxy (Nginx/Caddy): terminate TLS 1.3 and proxy `/` to `127.0.0.1:8080` with `X-Forwarded-Proto https`.

---

## 6. Deploying on Vercel Container Runtime (`Dockerfile.vercel`)

### Why `PYTHON_ENTRYPOINT_NOT_FOUND` Occurred
Vercel's build detector looks for `Dockerfile.vercel` (or `Containerfile.vercel`) at the repository root to build a Container Function. Plain `Dockerfile` is ignored during auto-detection; without `Dockerfile.vercel`, Vercel detected `analytics/requirements.txt` and `analytics/protopool_analytics.py` and tried to build a Python entrypoint.

### Exact Vercel Project Configuration
1. **Repository Files Added:**
   - [Dockerfile.vercel](../Dockerfile.vercel): multi-stage Eclipse Temurin JDK 25 build -> JRE 25 + `python3`, `python3-pandas`, `python3-numpy`, listening on `0.0.0.0:${PORT:-80}` (`EXPOSE 80`).
   - [.dockerignore](../.dockerignore) & [.vercelignore](../.vercelignore): exclude `.env`, `.git`, `backend/target`, `node_modules`, and `__pycache__`.
2. **Vercel Dashboard Settings:**
   - **Framework Preset:** Select **Container** (or leave auto-detected via root `Dockerfile.vercel`).
   - **Root Directory:** `.` (repository root — so `backend/`, `frontend/`, and `analytics/` are all inside build context).
   - **Build Command / Install Command / Output Directory overrides:** Leave **disabled / blank** so Vercel executes `Dockerfile.vercel`.
3. **Required Vercel Production Environment Variables:**
   - `DB_URL`: External managed MySQL 8+ JDBC URL with TLS (`jdbc:mysql://<external-host>:<port>/protopool?sslMode=REQUIRED&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true`). *Never use `localhost` or `127.0.0.1` in Vercel!*
   - `DB_USERNAME`: `protopool_app` (DML-only after DBA runs `schema.sql` and `V003`–`V007`).
   - `DB_PASSWORD`: Database password.
   - `JWT_SECRET`: High-entropy random string (`>= 32` bytes).
   - `COOKIE_SECURE`: `true` (mandatory for HTTPS `protopool_access_token` cookies).
   - `CORS_ALLOWED_ORIGINS`: `https://<your-project>.vercel.app` (and custom domain if attached).
   - `SPRING_PROFILES_ACTIVE`: `mysql`
   - `FORWARD_HEADERS_STRATEGY`: `native` (configured default in `application.yml`).
   - `DB_POOL_MAX`: `5` (configured default to prevent external MySQL connection exhaustion across autoscale replicas).
   - `PORT`: Optional in Project Settings (`Dockerfile.vercel` defaults to `80` when unset, or respects `PORT` if explicitly set e.g. `8080`).
   - `PROTOPOOL_UPLOAD_DIRECTORY`: `/tmp/protopool-images` (default in `Dockerfile.vercel`).

### Vercel Runtime Compatibility & Hosting Limitations
- **JWT Auth & Cookies (`SUPPORTED`):** Stateless `HttpOnly`, `SameSite=Lax` JWT cookies + `X-XSRF-TOKEN` work same-origin over HTTPS when `COOKIE_SECURE=true` and `FORWARD_HEADERS_STRATEGY=native`.
- **External MySQL & Analytics (`SUPPORTED`):** Spring Data JPA (`ddl-auto=validate`) works against external MySQL 8+ over TLS, and `analytics/protopool_analytics.py` executes cleanly in-container via installed `python3-pandas` + `python3-numpy` (with Java fallback). Expect JVM + Spring cold-start latency (~3–8s) when scaling up from zero.
- **In-Process `@Scheduled` Jobs (`LIMITATION`):** `BookingExpiryScheduler` and `WaitlistScheduler` run inside the container only while warm. Vercel Container Functions scale to zero after 5 minutes idle in Production (30s Preview), so unattended background expiry/waitlist sweeps stop when idle; run an always-on host/worker (e.g., VPS/Render/Railway or external scheduler calling admin reconciliation) if strict 60-second background sweeps while idle are required.
- **Uploaded Equipment Images (`LIMITATION`):** `LocalListingImages` stores uploaded photos in `/tmp/protopool-images`, which is **ephemeral** per container instance and lost upon scale-to-zero, redeploy, or across concurrent replicas. Built-in sample assets (`/assets/samples/*.webp`) persist inside the JAR, while persistent user-uploaded photos require external object storage (e.g., Vercel Blob/S3). Vercel also caps HTTP request bodies at **4.5 MB** (`413` for larger multipart uploads).

---

## 7. Deploying on Render Free Web Service (512 MB Docker)

ProtoPool includes [render.yaml](../render.yaml) and memory-bounded `JAVA_OPTS` in [Dockerfile](../Dockerfile) specifically tuned for Render's **512 MB RAM Free Web Service**:
1. **Why earlier container defaults risked OOM on 512 MB:** `-XX:MaxRAMPercentage=75.0` (~384 MB heap) plus Metaspace, thread stacks, and an optional Python Pandas/NumPy child process could exceed Render Free's 512 MB limit.
2. **Fixes Applied:**
   - [Dockerfile](../Dockerfile) now configures `JAVA_OPTS` with `-XX:+UseSerialGC -XX:MaxRAMPercentage=45.0 -XX:MaxMetaspaceSize=96m -Xss512k -XX:ReservedCodeCacheSize=48m -XX:TieredStopAtLevel=1` (overridable on higher-memory plans).
   - [render.yaml](../render.yaml) uses `runtime: docker`, `plan: free`, `healthCheckPath: /api/v1/health`, `DB_POOL_MAX=4`, and `PROTOPOOL_ANALYTICS_PYTHON_ENABLED=false` (so `OwnerAnalyticsService` uses its deterministic built-in Java engine without spawning a ~100 MB Python Pandas subprocess inside 512 MB RAM).
3. **Render Dashboard Setup:**
   - Connect the GitHub repo as a **Blueprint** (`render.yaml`) or **Web Service -> Docker** (`Dockerfile`).
   - Exact Blueprint / Web Service fields:
     - **Runtime:** `Docker` (`Dockerfile Path: ./Dockerfile`, `Docker Context: .`)
     - **Plan:** `Free` (`512 MB RAM`)
     - **Branch:** `main`
     - **Health Check Path:** `/api/v1/health`
     - **Fixed Non-Secret Variables:** `SPRING_PROFILES_ACTIVE=mysql`, `SERVER_ADDRESS=0.0.0.0`, `COOKIE_SECURE=true`, `DB_POOL_MAX=4`, `PROTOPOOL_UPLOAD_DIRECTORY=/tmp/protopool-images`, `PROTOPOOL_SEED_DEMO_EQUIPMENT=false`, `PROTOPOOL_SEED_DEMO_WORKSPACE=false`, `PROTOPOOL_ANALYTICS_PYTHON_ENABLED=false`
   - Supply external TLS-enabled MySQL 8+ credentials (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`), a strong `JWT_SECRET` (`>= 32` bytes), and exact `CORS_ALLOWED_ORIGINS` (`https://<your-service>.onrender.com`) — **never commit secrets**.
   - **Free External Persistent MySQL Options:** Use an external managed MySQL 8+ service offering a free tier with TLS (for example Aiven Free MySQL or TiDB Cloud Serverless), and pre-apply `database/schema.sql` + `database/migrations/V003`–`V007` (`ddl-auto=validate` is enforced in production).
4. **Clearly Labelled Disposable Public Demo Option (Never Mix With Real User Data):**
   - If no persistent MySQL provider is connected yet and you temporarily want an isolated showcase demo on Render Docker (clearly labelled ephemeral demo; resets on container sleep/restart), override only in that isolated demo service: `SPRING_PROFILES_ACTIVE=dev`, `SPRING_DATASOURCE_URL=jdbc:h2:mem:protopool_demo;MODE=MySQL;DB_CLOSE_DELAY=-1`, `PROTOPOOL_SEED_DEMO_EQUIPMENT=true`, `PROTOPOOL_SEED_DEMO_WORKSPACE=true`, `PROTOPOOL_ADMIN_EMAIL=demo-admin@protopool.local`, plus private temporary `PROTOPOOL_ADMIN_PASSWORD` / `PROTOPOOL_DEMO_PASSWORD`. Never use `dev` H2 for real user accounts or bookings.
5. **Render Free Plan Limitations (Honest Assessment):**
   - **Cold Starts / Spin-Down:** Render Free web services spin down after 15 minutes of inactivity (~30–60s cold boot on first request, plus stopped `@Scheduled` expiry/waitlist background sweeps while asleep until traffic resumes).
   - **Ephemeral Disk:** Without a paid Render Persistent Disk, uploaded equipment photos in `/tmp/protopool-images` reset on redeploy/restart (built-in sample `.webp` images live inside the JAR and always work).
   - **External Managed MySQL Required:** Render has no built-in managed MySQL on free tier; use an external managed MySQL 8+ provider with TLS (`sslMode=REQUIRED`).

---

## 8. Diagnosing Common Deployment Errors (Verified Root Causes)

| Platform / Issue | Actual Root Cause | Resolution |
|---|---|---|
| **Vercel (`PYTHON_ENTRYPOINT_NOT_FOUND`)** | Root lacked `Dockerfile.vercel`, causing Vercel to auto-detect `analytics/requirements.txt` as a Python app instead of Java 25 Spring Boot | Added [Dockerfile.vercel](../Dockerfile.vercel) with `EXPOSE 80` and `PORT=80` |
| **Railway (`Free plan resource provision limit exceeded`)** | Hosting account/trial resource quota exhausted (platform billing/plan quota, not an application bug) | Upgrade Railway plan or deploy via Docker to Render/VPS |
| **Cloudflare (`Unauthorized — Tunnel not found`)** | External `cloudflared` daemon lacked valid tunnel credentials/account token (operational tunnel config, not an application bug) | Recreate/authenticate tunnel in Cloudflare Zero Trust Dashboard or skip tunnel when using direct TLS PaaS |
| **Local Launch (`Port 8090 already in use`)** | Another local process was already listening on `:8090` | Stop the conflicting PID (`lsof -i :8090`) or start with `--server.port=8081` |


