# ProtoPool — Phase 5E: Student Booking, Availability & Waitlist UI Guide

> **Tagline:** *"Don't buy innovation. Share it."*  
> **Scope:** Phase 5E — Interactive rental availability & quotation panel on `equipment.html`, Student `My Bookings` (`my-bookings.html`), Student `My Waitlist` (`my-waitlist.html`), In-App `Notifications` (`notifications.html`), upgraded Student Hub on `dashboard.html`, and shared ES-module security/async patterns.

---

## 1. End-to-End Student Booking & Waitlist Journey

1. **Discover Hardware (`marketplace.html` -> `equipment.html?id={id}`):**
   - Student inspects equipment image, verified owner badge, pickup location, and technical specifications.
   - `booking-panel.js` renders interactive date selectors defaulting to `today + 1` → `today + 3` in **`Asia/Kolkata`** (`Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Kolkata" })`) following start-inclusive, end-exclusive semantics.
2. **Live Availability & Authoritative Quotation:**
   - Every date or quantity change triggers a `220ms` debounced, **`AbortController`**-guarded `Promise.all` fetch to `/api/v1/equipment/{id}/availability` and `/api/v1/equipment/{id}/quote`.
   - Monotonically increasing revision counters (`rev === checkSequence`) prevent out-of-order network responses from overwriting newer selections.
   - Pricing (daily rate, rental subtotal, refundable security deposit, total estimated INR) comes strictly from backend `BigDecimal` calculations.
3. **Submit `PENDING` Booking OR Join FIFO Waitlist:**
   - **If available:** **Request Booking** submits `POST /api/v1/bookings` with `HttpOnly` JWT cookie + `X-XSRF-TOKEN` CSRF header, disables duplicate clicks in-flight, and displays `bookingReference` + **`PENDING — Awaiting owner approval`** badge (never shown as confirmed).
   - **If insufficient capacity:** **Join Waitlist** submits `POST /api/v1/waitlist`, showing assigned **FIFO Position `#N`** (`WAITING`) and clearly reminding that notifications offer a conversion window rather than a physical inventory hold.
4. **Track & Manage Rentals (`my-bookings.html`, `my-waitlist.html`, `notifications.html`):**
   - **`my-bookings.html`:** Live backend KPI counts (`Total`, `Pending approval`, `Confirmed`, `Cancelled`, `Completed`), search/status/date filters, pagination, Booking Detail `<dialog>`, and eligible cancellation confirmation `<dialog>`.
   - **`my-waitlist.html` & `notifications.html`:** Live FIFO queue positions, notification countdown / deadline display, `Leave Waitlist`, and atomic `Convert to Booking` (`POST /api/v1/waitlist/{id}/convert`) handling `409 Conflict` cleanly if capacity changed before conversion.
   - **`dashboard.html` & Notification Bell:** Student Hub cards (`Browse Equipment`, `My Bookings`, `My Waitlist`, `Notifications`, `Wishlist`, `Profile`) + authenticated notification bell badge (`initStudentNotificationBell`) refreshing gently on visible tabs every `60s`.

---

## 2. Advanced JavaScript & Security Architecture

| Concept | Actual Code Reference | Purpose |
|---|---|---|
| **ES Modules (`import`/`export`)** | `booking-shared.js`, `booking-panel.js`, `my-bookings.js`, `my-waitlist.js`, `notifications.js` | Zero global namespace pollution; clean shared formatting & auth guards |
| **`AbortController` + Sequence Counter** | `api.js#requestJson`, `booking-panel.js#runAvailabilityCheck` | Cancels superseded in-flight availability/quote fetches on rapid input |
| **Debouncing** | `booking-shared.js#debounce`, `booking-panel.js` | Prevents spamming backend APIs while typing quantities or stepping dates |
| **`Promise.all` Parallel Queries** | `booking-panel.js`, `my-bookings.js`, `notifications.js`, `workspace.js` | Loads availability+quote and KPI status counts concurrently |
| **Event Delegation** | `my-bookings.js`, `my-waitlist.js`, `notifications.js` | Single delegated click listener handles View/Cancel/Leave/Convert on dynamic cards |
| **XSS Defense (Zero `innerHTML`)** | `make()`, `document.createTextNode()`, explicit `.textContent` | All equipment names, student notes, and cancellation reasons are safely text-escaped |
| **Cookie Auth + CSRF + Safe Return** | `api.js`, `auth.js`, `booking-shared.js#requireStudentSession` | Zero tokens in `localStorage`; safe same-origin `?next=...` login redirects; `400/401/403/404/409/429/500` handling |

---

## 3. Responsive Breakpoints & Manual Browser Demo Steps

- Tested across **Desktop (`1280px`)**, **Tablet (`768px`)**, and **Mobile (`390px`)** (`frontend/css/booking.css`) with zero horizontal overflow (`scrollWidth <= innerWidth`).
- **Manual Demo Walkthrough:**
  1. Start server on `http://127.0.0.1:8081` (`mysql` profile).
  2. Sign in as a `STUDENT` (or register at `/register.html`) -> inspect the 6 Student Hub cards on `/dashboard.html`.
  3. Open `/marketplace.html`, select an active item, test date/quantity changes on `/equipment.html?id=...`, submit a booking (`PENDING`), and inspect `/my-bookings.html`.
  4. On a booked-out slot, click **Join Waitlist**, verify position `#1` on `/my-waitlist.html`, cancel the holding confirmed booking, and inspect the notification bell & `/notifications.html` to convert!

---

## 4. Hinglish Summary & Viva Questions

- **Frontend Race Conditions kaise roke?** Jab student jaldi-jaldi dates badalta hai toh purani slow API response nayi UI ko overwrite na kare — isliye **`AbortController`** purani fetch cancel karta hai aur **`checkSequence` revision check** sirf latest response ko DOM par render hone deta hai!
- **XSS Security kaise ensure ki?** Kahin bhi user input (`purposeNotes`, `cancellationReason`, `equipmentName`) ko `innerHTML` mein nahi daala gaya; har jagah `document.createElement` + `.textContent` use hua hai.
- **JWT kahan store hota hai?** Sirf `HttpOnly`, `SameSite=Lax` cookie mein (kabhi `localStorage` mein nahi!), aur write calls ke saath `X-XSRF-TOKEN` header jaata hai.

**Viva Q&A:**
1. **Q: Why use `AbortController` + sequence IDs instead of debouncing alone?**  
   **A:** Debouncing waits before sending, whereas `AbortController` cancels an *already dispatched* slower HTTP request so network out-of-order delivery never flashes stale availability or wrong prices.
2. **Q: How does `equipment.html` handle timezone differences?**  
   **A:** Minimum pickup dates and day-difference calculations use `Asia/Kolkata` (`Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Kolkata" })`) matching the backend `Clock`, and final validation/pricing always uses backend responses as the single source of truth.
