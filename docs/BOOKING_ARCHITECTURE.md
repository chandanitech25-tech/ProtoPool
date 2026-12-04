# ProtoPool — Phase 5A: Rental Booking Architecture, Date Availability & Sweep-Line DSA

> **Tagline:** *"Don't buy innovation. Share it."*  
> **Scope:** Phase 5A & 5B — Normalized booking foundation (`bookings`, `booking_items`, `waitlist_queue`), additive migration `V005__rental_bookings.sql`, start-inclusive/end-exclusive date availability engine (`Asia/Kolkata`), `O(n log n)` sweep-line demand algorithm, BigDecimal quotation & immutable booking snapshots, duplicate/concurrency-safe `PENDING` creation, FIFO waitlist model, and isolated student/owner retrieval APIs.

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

## 6. FIFO Waitlist Design (`WaitlistQueueRepository`)

- Entries wait with status `WAITING` and deterministic order `ORDER BY w.joinedAt ASC, w.id ASC`.
- When future Phase 5B/5C releases capacity (cancellation or expiry of a `CONFIRMED`/`PENDING` slot), the engine scans overlapping `WAITING` entries `(equipment_id, startDate < slotEnd, endDate > slotStart)` in strict FIFO order, re-running `BookingAvailabilityService` per candidate date window to find the first entry whose `requestedQuantity` fits cleanly without peeking/locking unrelated equipment.

---

## 7. Read-Only REST Endpoints (Phase 5A)

| Method & Path | Access | Output |
|---|---|---|
| `GET /api/v1/equipment/{id}/availability?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD&quantity=1` | Public (`ACTIVE`) / Owner (`INACTIVE`) | Aggregate working capacity, damaged/maintenance exclusions, peak concurrent bookings, available count & `fulfillable` boolean (zero student/owner PII) |
| `GET /api/v1/equipment/{id}/quote?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD&quantity=1` | Public (`ACTIVE`) / Owner (`INACTIVE`) | Server-calculated `INR` quotation (`dailyRate`, `rentalSubtotal`, `refundableDeposit`, `totalEstimatedAmount`, availability flag) |

---

## 8. Phase 5B Booking Request Creation, Snapshot Immutability & Concurrency Strategy

Implemented in `BookingService`, `StudentBookingController`, and `OwnerBookingController`:

1. **Canonical Lock Order Extension (Zero Deadlocks):**
   $$\texttt{EquipmentListing} \prec \texttt{EquipmentInventory} \prec \texttt{EquipmentAsset} \prec \texttt{MaintenanceRecord} \prec \texttt{Booking}$$
   - `POST /api/v1/bookings` acquires **`LockModeType.PESSIMISTIC_WRITE` on parent `EquipmentListing`** *first*, serializing concurrent requests for the same equipment ID alongside `EquipmentService.edit(...)` and `InventoryService` stock/maintenance mutations.
   - For future multi-equipment project bookings, `equipmentId` locks MUST be acquired in **strictly ascending ID order (`eqId1 < eqId2 < ...`)**.
2. **Duplicate & Simultaneous Submission Guard (Database-Backed Idempotency):**
   - While holding the `PESSIMISTIC_WRITE` lock on `EquipmentListing`, `BookingService` queries `BookingRepository.existsActiveDuplicateForWindow(studentId, equipmentId, startDate, endDate, [PENDING, CONFIRMED, ISSUED])`.
   - Accidental repeat button clicks, browser refreshes, network retries, and 8-thread simultaneous identical HTTP POSTs serialize cleanly: the first creates `1` `PENDING` `Booking` + `1` `BookingItem`, and all duplicates return **`409 Conflict` (`DuplicateResourceException`)**.
   - Legitimate repeat bookings on **different dates**, **other equipment**, or after **`CANCELLED` / `REJECTED` / `EXPIRED` / `RETURNED`** terminal states remain permitted.
3. **Immutable Monetary Snapshots (`dailyRateSnapshot`, `rentalSubtotal`, `refundableDepositSnapshot`, `totalEstimatedAmount`):**
   - Server computes rates via `RentalQuotationService` (`BigDecimal`, scale `2`, `RoundingMode.HALF_UP`) and persists exact snapshots on **both `Booking` and `BookingItem`** (`client`-submitted totals/prices are ignored).
   - Subsequent owner edits to `EquipmentListing.dailyRate` or `deposit` never mutate historical booking snapshots.
4. **Physical Inventory & Stock-Drop Consistency Policy:**
   - Creating a `PENDING` booking does **not** deduct `EquipmentInventory.availableQuantity` or increment `reservedQuantity` (capacity stays uncommitted until explicit Phase 5C owner approval).
   - Because `BookingAvailabilityService` reads live `EquipmentInventory` (`available + reserved + issued`, excluding `DAMAGED`/`MAINTENANCE`/`RETIRED`), if an owner later puts hardware into maintenance or marks damage before approval, pending/future availability automatically reflects the reduced healthy pool.
5. **Phase 5B Endpoints & Strict Access Isolation:**
   - `POST /api/v1/bookings` (`ACTIVE` `STUDENT` only; blocks self-booking, suspended/unverified owners, inactive listings, invalid windows/quantities) -> `201 Created` (`PP-YYYYMMDD-XXXXXXXX`).
   - `GET /api/v1/bookings`, `GET /api/v1/bookings/{id}`, `GET /api/v1/bookings/reference/{bookingReference}` -> paginated, deterministic sort (`requestedAt DESC, id DESC` or `startDate`), third parties receive `404` to prevent enumeration.
   - `GET /api/v1/owner/bookings`, `GET /api/v1/owner/bookings/summary` -> verified `OWNER`/`CLUB_ADMIN` only, scoped by `owner.id` with status counts and `INR` pending/active totals.

---

## 9. Hinglish Quick Summary

- **Availability kaise nikalti hai?** Sirf healthy physical units (`available + reserved + issued`) count hoti hain — `damaged`, `maintenance`, aur `retired` alag rakhi jaati hain. Phir `CONFIRMED` aur `ISSUED` bookings ke dates par **Sweep-Line algorithm ($O(n \log n)$)** chala kar exact maximum overlap (`peakConcurrent`) nikaalte hain, taaki non-overlapping dates (jaise 10–13 aur 13–16) same machine ko reuse kar sakein!
- **Overdue equipment ka rule:** Agar koi `ISSUED` equipment apni `endDate` ke baad bhi return nahi hua hai, toh system usko aane wali future dates ke liye busy maan kar chalta hai jab tak `RETURNED` na ho jaaye.
- **`PENDING` booking creation & Price Snapshot (Phase 5B):** Student `POST /api/v1/bookings` bhejta hai toh server `EquipmentListing` par `PESSIMISTIC_WRITE` lock laga kar duplicate active window check + live availability verify karta hai, aur server-calculated `dailyRate`, `deposit`, aur `totalEstimatedAmount` ko booking mein **freeze (snapshot)** kar deta hai — taaki baad mein owner rent badhaye toh purani booking ka rate change na ho! Physical stock `PENDING` par change nahi hota.
- **Double-click ya simultaneous request protection:** Ek student same equipment + same dates par multiple parallel requests bhej de toh lock ke kaaran sirf **1** `PENDING` booking banti hai aur baaki ko clean `409 Conflict` milta hai. Cancelled/returned ya doosri dates ke liye nayi booking allowed rehti hai!

---

## 10. Viva Questions & Answers

1. **Q: Why is summing all bookings that overlap `[startDate, endDate)` wrong?**  
   **A:** Two overlapping sub-bookings inside your window might NOT overlap *each other* (e.g., Dec 10–12 and Dec 14–16 inside a Dec 10–17 query). Summing `2 + 2 = 4` double-counts sequential reuses of the exact same hardware, whereas the **Sweep-Line** computes the true maximum simultaneous demand (`2`) in $O(n \log n)$.
2. **Q: Why does `[startDate, endDate)` sort `-qty` events before `+qty` events on the same date?**  
   **A:** Under start-inclusive, end-exclusive intervals, a booking ending on Dec 13 frees hardware *before* a new booking starting on Dec 13 takes it. Processing `-qty` before `+qty` ensures back-to-back handovers never create a false peak spike.
3. **Q: How do you avoid double-counting `EquipmentInventory.reservedQuantity` alongside the `bookings` table?**  
   **A:** Physical working capacity sums `available + reserved + issued`, and future/active `CONFIRMED`/`ISSUED` bookings are subtracted via the sweep-line against that total working pool — preventing `reserved` from being deducted twice while also isolating damaged/maintenance/retired hardware.
4. **Q: Why store price snapshots in `bookings` and `booking_items` instead of reading `EquipmentListing.dailyRate` dynamically?**  
   **A:** Rental rates and deposits can be updated by owners at any time. Storing immutable snapshots (`daily_rate_snapshot`, `rental_subtotal`, `refundable_deposit_snapshot`, `total_estimated_amount`) guarantees accounting auditability and ensures a student pays the exact amount quoted at submission time.
5. **Q: How does Phase 5B prevent double-clicks and simultaneous identical booking requests without altering physical inventory?**  
   **A:** `BookingService.createBooking` acquires a database `PESSIMISTIC_WRITE` lock on `EquipmentListing` (preserving canonical lock order) before checking `existsActiveDuplicateForWindow` (`PENDING`, `CONFIRMED`, `ISSUED`) and sweep-line availability. Thus concurrent threads execute serially for that equipment, creating at most one booking while returning `409 Conflict` for duplicates—all while keeping `EquipmentInventory` untouched during `PENDING`.
