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
