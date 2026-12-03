# ProtoPool — REST API Reference (Phases 1–3)

All endpoints return a consistent `ApiResponse<T>` JSON envelope (`{ "success": boolean, "message": string, "data": T, "timestamp": ISO-8601 }`), except binary image downloads (`/api/v1/equipment/{id}/image`) and `/actuator/health`.

## 1. Health & Diagnostics

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/health` | Public | Minimal application & database connectivity summary (`UP` / `DEGRADED`) |
| `GET` | `/api/v1/health/ping` | Public | Lightweight reachability check (`pong`) |
| `GET` | `/api/v1/admin/diagnostics` | `PLATFORM_ADMIN` | Full runtime diagnostics (Java version, active Spring profile, DB engine/version, module list) |

## 2. Authentication & Session (`HttpOnly` JWT Cookie + CSRF)

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/auth/csrf` | Public | Issues `XSRF-TOKEN` cookie for browser state-changing requests |
| `GET` | `/api/v1/auth/session` | Public | Returns `{"authenticated": true\|false}` (`200 OK`, avoids anonymous `401` noise) |
| `POST` | `/api/v1/auth/register` | Public + CSRF | Registers `STUDENT`, `OWNER`, or `CLUB_ADMIN` (`PLATFORM_ADMIN` blocked with `403`); sets `HttpOnly` JWT cookie |
| `POST` | `/api/v1/auth/login` | Public + CSRF | Validates credentials with BCrypt + brute-force throttling (`429` after 5 failures); sets `HttpOnly` JWT cookie |
| `POST` | `/api/v1/auth/logout` | Public + CSRF | Clears `protopool_access_token` cookie |

## 3. User Profile, Dashboard & Verification

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/users/me` | Authenticated | Returns current user's profile (`UserProfileResponse`, never exposes `passwordHash`) |
| `PUT` | `/api/v1/users/me` | Authenticated | Updates permitted profile fields (`fullName`, `institutionName`, `phoneNumber`, `bio`) |
| `GET` | `/api/v1/users/me/dashboard` | Authenticated | Returns role-specific workspace summary & verification guidance |
| `GET` | `/api/v1/users/me/verification-requests` | Authenticated | Lists current user's verification submission history |
| `POST` | `/api/v1/users/me/verification-requests` | `OWNER` / `CLUB_ADMIN` | Submits or resubmits organizational verification request |
| `GET` | `/api/v1/users/me/privileged-access` | Verified `OWNER` / `CLUB_ADMIN` / `PLATFORM_ADMIN` | Confirms unlocked privileged custodian status (`403` otherwise) |

## 4. Platform Admin Verification Queue

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/admin/verification-requests` | `PLATFORM_ADMIN` | Lists verification queue (optional `?status=PENDING\|VERIFIED\|REJECTED`) |
| `POST` | `/api/v1/admin/verification-requests/{id}/approve` | `PLATFORM_ADMIN` | Atomically approves request & sets user `verificationStatus = VERIFIED` |
| `POST` | `/api/v1/admin/verification-requests/{id}/reject` | `PLATFORM_ADMIN` | Rejects request with required `remarks` & sets user `verificationStatus = REJECTED` |

## 5. Equipment Marketplace, Owner Inventory & Wishlist (Phase 3)

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/categories` | Public | Lists all 12 robotics & prototyping equipment categories |
| `GET` | `/api/v1/equipment` | Public | Searches/filters `ACTIVE` listings from verified active owners (`q`, `categoryId`, `minPrice`, `maxPrice`, `condition`, `location`, `sort=newest\|priceAsc\|priceDesc`, `page`, `size`) |
| `GET` | `/api/v1/equipment/{id}` | Public (active) / Owner (own inactive) | Returns full listing details and technical specifications (`404` for unauthorized inactive listings) |
| `GET` | `/api/v1/equipment/{id}/image` | Public (active) / Owner (own inactive) | Serves sanitized JPEG image bytes (`Cache-Control: no-store`) |
| `GET` | `/api/v1/owner/equipment` | Verified `OWNER` / `CLUB_ADMIN` | Lists the authenticated custodian's own equipment listings |
| `POST` | `/api/v1/owner/equipment` | Verified `OWNER` / `CLUB_ADMIN` | Creates a new equipment listing (`201 Created`) |
| `PUT` | `/api/v1/owner/equipment/{id}` | Listing Owner (`OWNER` / `CLUB_ADMIN`) | Updates own listing with optimistic `@Version` check (`409 Conflict` if stale, `404` if not owner) |
| `PATCH` | `/api/v1/owner/equipment/{id}/status` | Listing Owner (`OWNER` / `CLUB_ADMIN`) | Toggles `ACTIVE` / `INACTIVE` with `@Version` check |
| `POST` | `/api/v1/owner/equipment/{id}/image` | Listing Owner (`OWNER` / `CLUB_ADMIN`) | Uploads & re-encodes JPEG/PNG photo (≤ 4 MiB, ≤ 12 MP) with rollback cleanup |
| `GET` | `/api/v1/wishlist` | Authenticated | Returns saved public active listings for current user |
| `PUT` | `/api/v1/wishlist/{id}` | Authenticated | Saves active public listing idempotently to current user's wishlist |
| `DELETE` | `/api/v1/wishlist/{id}` | Authenticated | Removes listing from current user's wishlist |
