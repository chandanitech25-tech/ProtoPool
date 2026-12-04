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

