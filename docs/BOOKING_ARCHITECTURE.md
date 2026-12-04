# ProtoPool — Phase 5A: Rental Booking Architecture, Date Availability & Sweep-Line DSA

> **Tagline:** *"Don't buy innovation. Share it."*  
> **Scope:** Phase 5A–5C — Normalized booking foundation (`bookings`, `booking_items`, `waitlist_queue`), additive migration `V005__rental_bookings.sql`, start-inclusive/end-exclusive date availability engine (`Asia/Kolkata`), `O(n log n)` sweep-line demand algorithm, BigDecimal quotation & immutable booking snapshots, concurrency-safe `PENDING` creation, owner approval/rejection, student/owner cancellation, automatic scheduled expiry, and physical stock conflict protection.

---

## 1. Booking Lifecycle & Valid State Transitions (`BookingLifecycle`)

| From State | Allowed Next States | Consumes Future Capacity? | Rules & Ownership |
|---|---|---|---|
| *(Creation)* | `PENDING` | **No** | Pending requests never block confirmed slots or real physical stock. |
| `PENDING` | `CONFIRMED`, `REJECTED`, `CANCELLED`, `EXPIRED` | Only `CONFIRMED` -> **Yes** | Owner approval (`CONFIRMED`) must re-check sweep-line availability atomically under lock before accepting. |
| `CONFIRMED` | `ISSUED`, `CANCELLED`, `EXPIRED` | `ISSUED` -> **Yes** | Physical handover moves unit to `ISSUED`; cancellation frees slot & triggers future FIFO waitlist promotion. |
| `ISSUED` | `RETURNED` | Released on `RETURNED` | Overdue `ISSUED` (`endDate < today`) conservatively continues blocking capacity across future dates until physically returned. |
| `REJECTED`, `CANCELLED`, `EXPIRED`, `RETURNED` | *(Terminal)* | **No** | No outgoing state transitions permitted. |

---

## 2. Database Entities & Schema (`V005__rental_bookings.sql`)

```mermaid
erDiagram
    USERS ||--o{ BOOKINGS : borrows
    USERS ||--o{ BOOKINGS : owns
    EQUIPMENT_LISTINGS ||--o{ BOOKINGS : rented_in
    BOOKINGS ||--|{ BOOKING_ITEMS : contains
    EQUIPMENT_LISTINGS ||--o{ BOOKING_ITEMS : line_equipment
    EQUIPMENT_ASSETS o|--o{ BOOKING_ITEMS : assigned_unit
    USERS ||--o{ WAITLIST_QUEUE : waits_in
    EQUIPMENT_LISTINGS ||--o{ WAITLIST_QUEUE : queues_for
```

- **`bookings`:** Unique `booking_reference`, FKs to `student_id`, `owner_id`, `equipment_id`, `requested_quantity > 0`, `start_date`, `end_date` (`end_date > start_date`), `rental_days`, `status`, immutable monetary snapshots (`daily_rate_snapshot`, `rental_subtotal`, `refundable_deposit_snapshot`, `total_estimated_amount`), audit timestamps (`requested_at`, `approved_at`, `expires_at`, `issued_at`, `returned_at`), `@Version`, and composite index `idx_booking_avail (equipment_id, status, start_date, end_date)`.
- **`booking_items`:** Line-item extensibility for multi-item project kits (1:1 per booking in Phase 5 MVP, extensible later) with optional `asset_id` link (`SET NULL`).
- **`waitlist_queue`:** Student FIFO queue indexed by `(equipment_id, status, joined_at ASC, id ASC)` for deterministic `joined_at` + primary-key tie-breaking.

---

## 3. Date-Based Availability Engine & Double-Counting Prevention

1. **Date Interval Convention:** **Start-inclusive, End-exclusive (`[startDate, endDate)`).**  
   - Example: `[2026-12-10, 2026-12-13)` = `3` rental days (`ChronoUnit.DAYS.between`).  
   - Back-to-back bookings `[Dec 10, Dec 13)` and `[Dec 13, Dec 16)` **do NOT overlap** (units returned/released at boundary `Dec 13` are reusable starting `Dec 13`).
   - Business timezone defaults to `Asia/Kolkata` (`protopool.booking.timezone`).
2. **Physical Capacity vs Future Reservations (Zero Double-Counting):**
   $$\text{Working Capacity } C = \text{availableQuantity} + \text{reservedQuantity} + \text{issuedQuantity}$$
   - `DAMAGED`, `MAINTENANCE`, and `RETIRED` units are **excluded** because completion dates for unknown damage/maintenance cannot be safely promised to future borrowers.
   - Because $C$ sums `available + reserved + issued`, physical `reserved` / `issued` buckets are counted **once** alongside `BookingRepository.findRelevantCapacityBookings(...)` rather than subtracting both `reserved` AND overlapping `CONFIRMED` bookings!
   - If any untracked physical `issued` units exist outside `bookings` (`untrackedIssued = max(0, inv.issuedQuantity - sumIssuedBookings)`), they are conservatively subtracted from $C$.
   - Overdue `ISSUED` bookings (`status == ISSUED && endDate < today`) conservatively block capacity over the entire `[reqStart, reqEnd)` query window until returned.

---

## 4. Sweep-Line Algorithm (`O(n log n)`) — Why Naive Summing Fails

### ❌ Naive Bug: Summing All Overlapping Bookings
Suppose Working Capacity $C = 3$ and someone queries `[Dec 10, Dec 16)`:
- Booking 1 (`[Dec 10, Dec 12)`, qty `2`)
- Booking 2 (`[Dec 14, Dec 16)`, qty `2`)
Naive sum adds `2 + 2 = 4 > 3` and falsely claims **0 availability**, even though the two reservations never overlap and 1 unit remains completely free on all days!

### ✅ ProtoPool Sweep-Line Solution (`AvailabilityCalculator.java`)
1. Query only `n` relevant capacity-consuming rows (`CONFIRMED`, `ISSUED` overlapping `[reqStart, reqEnd)` or overdue `ISSUED`).
2. Clip each booking to `[reqStart, reqEnd)` and emit 2 events: `(clippedStart, +qty)` and `(clippedEnd, -qty)`.
3. Sort $2n$ events in **$O(n \log n)$** (`date ASC`, tie-broken by **`delta ASC`** so `-qty` release events precede `+qty` acquire events on boundary dates).
4. Single **$O(n)$** scan computes exact `peakConcurrent`:
   $$\text{Available}([reqStart, reqEnd)) = \max(0,\; (C - \text{untrackedIssued}) - \text{peakConcurrent})$$
- **Time Complexity:** **$O(n \log n)$** (dominated by TimSort over $2n$ events) | **Space Complexity:** **$O(n)$**.

---

## 5. Rental Price Quotation (`RentalQuotationService.java`)

- Reads authoritative `dailyRate` and `deposit` strictly from `EquipmentListing` (never trusting client-supplied fees).
- Uses `BigDecimal` (`scale = 2`, `RoundingMode.HALF_UP`):
  - `rentalSubtotal = dailyRate * rentalDays * quantity`
  - `refundableDeposit = unitDeposit * quantity` (`0.00` when listing deposit is `null`)
  - `totalEstimatedAmount = rentalSubtotal + refundableDeposit`

---

## 6. FIFO Waitlist Design (`WaitlistQueueRepository`, `WaitlistService`, `WaitlistPromotionService`)

Detailed DSA & concurrency walkthrough: [WAITLIST_AND_DSA.md](WAITLIST_AND_DSA.md).

- Persistent FIFO queue stored in `waitlist_queue` with composite index `idx_waitlist_fifo (equipment_id, status, joined_at, id)` (`ORDER BY joined_at ASC, id ASC`).
- After committed capacity increases (`BookingService.cancel`, `BookingExpiryService.expireSingleBooking`, `InventoryService` stock growth / repair return, `MaintenanceService.completeMaintenance`, `EquipmentService.status(ACTIVE)`), `@TransactionalEventListener(phase = AFTER_COMMIT)` triggers `WaitlistPromotionService` (`REQUIRES_NEW`, `READ_COMMITTED`) to notify **at most 1 open candidate** (`WAITING -> NOTIFIED`) under strict head-of-line FIFO rules and `protopool.waitlist.notification-expiry-hours` (default `12`).
- Notified students convert atomically (`POST /api/v1/waitlist/{id}/convert`) via `BookingService.createPendingBookingUnderLock(...)` (`NOTIFIED -> CONVERTED` + `PENDING` `Booking`), preserving price snapshots and rolling back cleanly if capacity is no longer available.

---

## 7. Read-Only REST Endpoints (Phase 5A)

| Method & Path | Access | Output |
|---|---|---|
| `GET /api/v1/equipment/{id}/availability?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD&quantity=1` | Public (`ACTIVE`) / Owner (`INACTIVE`) | Aggregate working capacity, damaged/maintenance exclusions, peak concurrent bookings, available count & `fulfillable` boolean (zero student/owner PII) |
| `GET /api/v1/equipment/{id}/quote?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD&quantity=1` | Public (`ACTIVE`) / Owner (`INACTIVE`) | Server-calculated `INR` quotation (`dailyRate`, `rentalSubtotal`, `refundableDeposit`, `totalEstimatedAmount`, availability flag) |

---

## 8. Phase 5B & 5C: State Transitions, Locking, Isolation, Idempotency & Scheduled Expiry

Implemented across `BookingService.java`, `BookingExpiryService.java`, `BookingExpiryScheduler.java`, `StudentBookingController.java`, `OwnerBookingController.java`, `AdminBookingController.java`, and `InventoryService.java`:

1. **Booking Lifecycle & Valid Transitions (`BookingLifecycle.java`):**
   - **Phase 5C–5G Enabled:** `PENDING -> CONFIRMED`, `PENDING -> REJECTED`, `PENDING -> CANCELLED`, `PENDING -> EXPIRED`, `CONFIRMED -> CANCELLED`, **`CONFIRMED -> ISSUED`**, and **`ISSUED -> RETURNED`** (`owner-handover.html` & `BookingHandoverService`).
   - Detailed QR token security, SHA-256 hashing, asset assignment, mandatory inspection & overdue tracking documentation: [QR_AND_CUSTODY_ARCHITECTURE.md](QR_AND_CUSTODY_ARCHITECTURE.md).
   - Every mutation validates `BookingLifecycle.isTransitionAllowed(current, target)` and checks optional optimistic `@Version` (`409 Conflict` on stale updates).
2. **Database Locking & Canonical Lock Order (`PESSIMISTIC_WRITE`):**
   $$\texttt{EquipmentListing} \prec \texttt{EquipmentInventory} \prec \texttt{EquipmentAsset} \prec \texttt{MaintenanceRecord} \prec \texttt{Booking}$$
   - `createBooking`, `approveBooking`, `rejectBooking`, `cancelBookingInternal`, and `BookingExpiryService.expireSingleBooking` all lock parent `EquipmentListing` (`SELECT ... FOR UPDATE`) before touching inventory or booking rows, preventing AB-BA deadlocks with `EquipmentService.edit(...)` and `InventoryService` stock/maintenance mutations.
   - Multi-thread safety never relies solely on JVM `synchronized` locks — all serialization is enforced by database row locks in MySQL/InnoDB & H2.
3. **Transaction Isolation (`READ_COMMITTED`) vs MySQL `REPEATABLE READ` Stale Snapshots:**
   - MySQL InnoDB defaults to `REPEATABLE READ`, where an early non-locking `SELECT` (such as reading `users` for auth checks) creates a frozen MVCC read view snapshot. If a transaction then waits on `EquipmentListing FOR UPDATE` while a sibling commits a competing confirmation, an ordinary subsequent `SELECT` under `REPEATABLE READ` would miss the newly committed confirmation.
   - All booking write transactions (`createBooking`, `approveBooking`, `rejectBooking`, `cancelBookingInternal`, and `BookingExpiryService` `REQUIRES_NEW` expiry transactions) explicitly use `@Transactional(isolation = Isolation.READ_COMMITTED)` + scalar ID lookups prior to `PESSIMISTIC_WRITE` entity loading, ensuring post-lock availability queries always observe current committed booking data.
4. **ACID Properties & Transaction Rollback:**
   - **Atomicity:** Validation + capacity sweep-line + booking state/timestamp transition + `BookingItem` creation commit or roll back together. Failed approvals (`409` capacity shortfall, `409` expired, `400` inactive listing, `409` stale version) leave rows untouched in `PENDING`.
   - **Consistency:** Confirmed concurrent overlaps never exceed healthy physical `workingCapacity`, historical monetary snapshots stay frozen, and `CONFIRMED` capacity is released atomically once on cancellation.
   - **Isolation & Durability:** `READ_COMMITTED` + `PESSIMISTIC_WRITE` prevent lost updates and dirty/non-repeatable mutation races; committed states (`expiresAt`, `CONFIRMED`, `EXPIRED`, `CANCELLED`) survive MySQL restarts.
5. **Idempotency & Rejection/Cancellation Rules:**
   - **Creation (`createBooking`):** Under `EquipmentListing` lock, `existsActiveDuplicateForWindow` blocks repeated clicks, browser refreshes, retries, and concurrent duplicate submissions with `409 Conflict` while allowing terminal history rebooks and non-identical dates.
   - **Approval (`approveBooking`):** Repeated approve calls return `409 Conflict` (`Booking request is already confirmed`); expired `PENDING` requests return `409 Conflict`.
   - **Rejection (`rejectBooking`):** Owner/authorized `CLUB_ADMIN` only, mandatory `reason` (`3..500` chars) visible to student, zero physical stock changes.
   - **Cancellation (`cancelByStudent` / `cancelByOwner`):** `CANCELLED -> CANCELLED` is atomic and idempotent (`200 OK`, no double capacity release). Student cannot self-cancel a `CONFIRMED` booking once `today >= startDate` (`ISSUED`/`RETURNED` always rejected with `400`). Owner cancellations require a mandatory reason (`Cancelled by owner: ...`).
6. **Scheduled Expiry (`BookingExpiryService.java` + `BookingExpiryScheduler.java`):**
   - Configurable `protopool.booking.pending-expiry-hours` (default `48`) persists `expires_at` (`TIMESTAMP(6)`) using injectable `Clock` (`Asia/Kolkata`).
   - `BookingExpiryScheduler` runs periodically (`protopool.booking.expiry-sweep-ms`, disabled in H2 tests via `protopool.booking.expiry-scheduler-enabled=false` so tests control time deterministically via `BookingExpiryService.expireDuePendingBookingsAt(Instant)`).
   - Each overdue row is expired inside its own `PROPAGATION_REQUIRES_NEW` + `ISOLATION_READ_COMMITTED` transaction holding `EquipmentListing -> Booking` `PESSIMISTIC_WRITE`, so parallel schedulers or concurrent owner approvals never conflict (`CONFIRMED` bookings are never auto-expired).
7. **Physical Inventory vs Date-Based Reservation Consistency (`InventoryService.java`):**
   - Future `CONFIRMED` bookings do **NOT** subtract `EquipmentInventory.availableQuantity` or move units into physical `RESERVED` (so non-overlapping earlier slots remain bookable and physical inventory never double-counts).
   - Voluntary stock shrinkage (`EquipmentService.edit` decreasing quantity or direct `AVAILABLE -> RETIRED` in `InventoryService.adjustStock`) is blocked (`409 Conflict`) if it would drop `workingCapacity` below peak `CONFIRMED`/`ISSUED` commitment.
   - Genuine **safety-related damage reporting (`to == DAMAGED`) and emergency `MAINTENANCE` creation** are **never blocked** and **never silently cancel existing confirmed bookings**; instead, shortfall reservations surface explicitly via `GET /api/v1/owner/bookings/conflicts`, `GET /api/v1/owner/bookings/conflict-report` (distinguishing `CONFIRMED_SHORTFALL` from `PENDING_CAPACITY_BLOCK`), `OwnerBookingSummaryResponse.capacityConflictCount`, and `BookingResponse.capacityConflict` / `capacityShortfall`.
8. **Phase 5F Owner Calendar & Conflict Read Models (`OwnerBookingController.java`):**
   - `GET /api/v1/owner/bookings/calendar?from=...&to=...&equipmentId=...` solves paginated-table boundary gaps by querying all owner bookings overlapping `[from, to)` (`b.startDate < to && b.endDate > from`, max 62-day window) alongside per-equipment physical working/damaged/maintenance capacity in `Asia/Kolkata`.
   - Detailed UI walkthrough: [OWNER_BOOKING_UI.md](OWNER_BOOKING_UI.md).

---

## 9. Hinglish Quick Summary

- **Availability & Sweep-Line:** Healthy physical units (`available + reserved + issued`) mein se `CONFIRMED` + `ISSUED` bookings ka `O(n log n)` sweep-line peak overlap nikaalte hain. `PENDING` aur `CANCELLED`/`REJECTED`/`EXPIRED` capacity consume nahi karte.
- **Owner Approval (`PENDING -> CONFIRMED`):** Owner jab approve karta hai toh `EquipmentListing -> EquipmentInventory -> Booking` par `PESSIMISTIC_WRITE` lock + `READ_COMMITTED` isolation lagta hai, deadline & active status check hota hai, aur fresh sweep-line availability verify karke booking confirm hoti hai — purana price snapshot change nahi hota!
- **Reject & Cancel Rules:** Reject karte waqt owner ko reason dena mandatory hai jo student dekh sakta hai. Student `PENDING` ya pickup date se pehle `CONFIRMED` booking cancel kar sakta hai (idempotent retry = safe `200 OK`); rental start hone ke baad `CONFIRMED` par sirf owner mandatory reason ke saath cancel kar sakta hai. `ISSUED`/`RETURNED` kabhi cancel nahi ho sakte.
- **Automatic Expiry & Concurrency:** Har `PENDING` request ki `expires_at` MySQL mein save hoti hai (`48h` default via injectable `Clock`). Server restart ke baad bhi expired requests confirm nahi ho saktin aur scheduler unhe `REQUIRES_NEW` isolated locks se safely `EXPIRED` mark karta hai.
- **Stock Damage vs Retire Consistency:** Owner agar emergency damage/maintenance report kare toh system block nahi karta aur na hi student ki `CONFIRMED` booking chupchap cancel karta hai — balki `/api/v1/owner/bookings/conflicts` aur summary par alert dikha deta hai! Par bina wajah healthy stock retire (`AVAILABLE -> RETIRED`) karna jab confirmed bookings active hon, block (`409`) hota hai.

---

## 10. Viva Questions & Answers

1. **Q: Why is summing all bookings that overlap `[startDate, endDate)` wrong?**  
   **A:** Two overlapping sub-bookings inside your window might NOT overlap *each other* (e.g., Dec 10-12 and Dec 14-16 inside a Dec 10-17 query). Summing `2 + 2 = 4` double-counts sequential reuses of the exact same hardware, whereas the **Sweep-Line** computes the true maximum simultaneous demand (`2`) in $O(n \log n)$ time and $O(n)$ space.
2. **Q: Why does `[startDate, endDate)` sort `-qty` events before `+qty` events on the same date?**  
   **A:** Under start-inclusive, end-exclusive intervals, a booking ending on Dec 13 frees hardware *before* a new booking starting on Dec 13 takes it. Processing `-qty` before `+qty` guarantees zero false boundary spikes.
3. **Q: Why can MySQL `REPEATABLE READ` cause stale availability checks even WITH `PESSIMISTIC_WRITE` on `EquipmentListing`?**  
   **A:** Under InnoDB `REPEATABLE READ`, the MVCC read-view snapshot begins on the transaction's *first plain SELECT* (e.g., loading the user account). If Thread A waits on `EquipmentListing FOR UPDATE` while Thread B commits a `CONFIRMED` booking, Thread A's later non-locking `SELECT ... FROM bookings` would read from its older snapshot unless it uses `READ_COMMITTED` isolation (like ProtoPool's `@Transactional(isolation = Isolation.READ_COMMITTED)`).
4. **Q: What is the difference between a Race Condition, Critical Section, and Canonical Lock Ordering?**  
   **A:** A **race condition** happens when two threads interleave checking availability and confirming two overlapping bookings (double booking). The availability-check + status-update block is the **critical section**, protected at the DB row level via `PESSIMISTIC_WRITE`. Always acquiring locks in one global hierarchy (`EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord -> Booking`) prevents **AB-BA deadlocks**.
5. **Q: Why don't we deduct `EquipmentInventory.availableQuantity` when a future booking becomes `CONFIRMED`?**  
   **A:** Suppose today is Dec 4 and a booking is confirmed for Dec 20-23. Subtracting physical `AVAILABLE` today would wrongly prevent someone from booking that idle hardware on Dec 5-8! Physical buckets track hardware custody *right now*; date-based sweep-line tracks future time windows separately.
6. **Q: How is `BookingExpiryService` safe across server restarts and multiple scheduler instances?**  
   **A:** `expires_at` is persisted in MySQL (`bookings`), not kept in RAM, so expiry survives restarts. Each candidate booking executes inside a `REQUIRES_NEW` (`READ_COMMITTED`) transaction that locks `EquipmentListing -> Booking` with `PESSIMISTIC_WRITE` and re-verifies `status == PENDING && expired`, making concurrent scheduler ticks and approval races 100% idempotent and mutually exclusive.
7. **Q: Why is cancellation idempotent (`CANCELLED -> CANCELLED` returns `200 OK`) while duplicate confirmation returns `409 Conflict`?**  
   **A:** A student clicking "Cancel" twice wants the booking cancelled; repeating an already-completed cancellation safely returns the final `CANCELLED` state without modifying capacity or version. By contrast, duplicate confirmation or confirming an expired request signals a state conflict (`409`) so callers know the transition did not just re-reserve capacity.
