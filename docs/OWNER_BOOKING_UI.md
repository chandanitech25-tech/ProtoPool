# Phase 5F — Owner Booking Management, Calendar, Conflicts & Waitlist UI

This guide explains the architecture, UX workflow, JavaScript patterns, and security safeguards of ProtoPool's **Phase 5F Owner Booking Management Dashboard**, in plain English and beginner-friendly Hinglish.

---

## 1. Delivered Pages & Modules

1. **`frontend/owner-bookings.html` + `frontend/js/owner-bookings.js`**
   - Verified `OWNER` and `CLUB_ADMIN` SaaS workspace sharing `owner-shell.js` sidebar navigation and `inventory-workspace.css` + `booking.css` branding (navy `#0F172A`, white `#FFFFFF`, emerald/mint `#10B981`).
   - **KPI Strip (Global Server Metrics):** `totalBookings`, `pendingCount` + INR total, `confirmedCount` + INR total, `cancelledCount`, `rejectedCount`, `expiredCount` (`/api/v1/owner/bookings/summary`), `waitingCount + notifiedCount` (`/api/v1/owner/waitlist/summary`), and `confirmedShortfallCount + pendingBlockedCount` (`/api/v1/owner/bookings/conflict-report`). Metrics always come from backend aggregates—never derived from a single paginated list page.
   - **Availability Conflict Management (`#sec-conflicts`):** Separates critical **`CONFIRMED_SHORTFALL`** alerts (where damaged units, active maintenance repairs, overdue custody, or stock edits dropped healthy capacity below approved bookings) from **`PENDING_CAPACITY_BLOCK`** requests (blocked by overlapping confirmed bookings or stock/maintenance limits). Confirmed bookings are never silently cancelled and safety damage reporting is never blocked.
   - **Incoming Booking Requests (`#sec-requests`):** Search (`q`), status filter, equipment filter, IST pickup/return date filter, deterministic sorting (`newest`, `startDateAsc`, `startDateDesc`), pagination, and status-gated controls (`PENDING`: Review & Approve / Reject / Cancel; `CONFIRMED`: Cancel; terminal/active: Details only).
   - **Interactive Rental Reservation Calendar (`#sec-calendar`):** Monthly `Asia/Kolkata` grid backed by `GET /api/v1/owner/bookings/calendar?from=...&to=...`, retrieving all overlapping `PENDING`, `CONFIRMED`, and `ISSUED` bookings across pagination and month boundaries (`startDate < to && endDate > from`). Selecting any day displays equipment-by-equipment healthy working capacity vs confirmed/issued committed units, clearly separating pending requests (which never reduce confirmed capacity).
2. **`frontend/owner-waitlist.html` + `frontend/js/owner-waitlist.js`**
   - Read-only FIFO queue workspace backed by `/api/v1/owner/waitlist/summary` and `/api/v1/owner/waitlist`.
   - Shows equipment demand breakdown table, strict FIFO ordering banner (`joinedAt ASC, id ASC`), queue position (`FIFO #1`, etc.), response deadlines, and minimal student context (`studentName`, `studentInstitution` — no email/phone PII).
3. **`frontend/dashboard.html` + `frontend/js/workspace.js` + `frontend/js/owner-shell.js`**
   - Unified custodian header/sidebar navigation (`Booking Requests`, `Reservation Calendar`, `Waitlist Management`, `Inventory Management`, `Maintenance`, `My Equipment`, `Profile`) and live `#booking-brief` on the Owner Dashboard.

---

## 2. Approval, Rejection, Cancellation & Concurrency Flow

1. **Pre-Approval Availability Check (`#approve-dialog`):**
   - Clicking **Review & Approve** fetches fresh live capacity (`GET /api/v1/equipment/{id}/availability`) with `AbortController` before enabling **Confirm & Approve**.
   - Submitting sends `POST /api/v1/owner/bookings/{id}/approve` with `{ version, ownerNotes }` + CSRF `X-XSRF-TOKEN`.
   - If another owner tab approved a conflicting request first (`HTTP 409`), the UI closes the stale dialog, shows `#conflict-banner` (`Concurrent update conflict (409)` + **"Reload latest state"** button), and **never auto-retries**.
2. **Rejection (`#reject-dialog`):** Enforces mandatory rejection reason (`3..500` chars) client- and server-side (`POST /api/v1/owner/bookings/{id}/reject`).
3. **Owner Cancellation (`#cancel-dialog`):** Enforces mandatory reason (`>= 3` chars) on `PENDING` and `CONFIRMED` bookings (`POST /api/v1/owner/bookings/{id}/cancel`). Cancelling `CONFIRMED` frees sweep-line dates and automatically triggers `AFTER_COMMIT` FIFO waitlist notification.

---

## 3. Hinglish Summary (Quick Mentor Notes)

- **Owner Booking Dashboard (`owner-bookings.html`):** Verified owners aur club admins ko ek hi SaaS screen par 8 server-calculated KPIs, incoming student requests, IST calendar, aur availability conflict alerts milte hain.
- **No Fake Numbers / No Over-Approval:** Approval modal kholte hi backend se fresh availability check hota hai. Agar beech mein koi doosri booking confirm ho gayi ho, server `409 Conflict` deta hai aur frontend bina auto-retry kiye owner ko latest state reload karne ke liye kehta hai.
- **Calendar Completeness:** Calendar normal table pagination ke bajaye `/api/v1/owner/bookings/calendar` se pure month ke overlap bookings (`startDate < to && endDate > from`) laata hai. Confirmed/Issued reservations capacity lock karte hain, jabki Pending requests sirf indicator badge dikhate hain.
- **Strict FIFO Fairness:** `owner-waitlist.html` par owner queue demand aur deadlines dekh sakta hai, par FIFO order ko manually reorder ya bypass nahi kar sakta.

---

## 4. Manual Browser Verification Checklist

1. Run MySQL server at `http://127.0.0.1:8081` (`--spring.profiles.active=mysql`).
2. Sign in as a **Student** -> visit `/owner-bookings.html` -> confirm **Access restricted** guard (API returns `403`).
3. Sign in as an **Unverified Owner** -> visit `/owner-bookings.html` -> confirm verification gate (`#restricted`).
4. Sign in as a **Verified Owner**:
   - Open `/dashboard.html` -> verify `Booking Requests`, `Reservation Calendar`, `Waitlist Management`, `Inventory Management`, `Maintenance`, `My Equipment`, and `Profile`.
   - Open `/owner-bookings.html`: review a `PENDING` request via **Review & Approve**, reject another with a reason (`>= 3` chars), inspect dates on the IST calendar, verify conflict alerts if any overlap/maintenance shortfall exists, and test cancellation of a `CONFIRMED` booking.
   - Open `/owner-waitlist.html`: verify FIFO order (`#1`), equipment breakdown, and absence of private student email/phone.
