# ProtoPool — FIFO Waitlist Queue & DSA Architecture Guide

> **Tagline:** *"Don't buy innovation. Share it."*  
> **Scope:** Phase 5D — Persistent FIFO Waitlist Automation (`waitlist_queue`), indexed queue position queries, `AFTER_COMMIT` availability notifications, strict head-of-line blocking, notification expiry & booking conversion concurrency.

---

## 1. Core Data Structure: Database-Backed Persistent FIFO Queue

- **FIFO Principle (First-In, First-Out):** Jo student kisi unavailable equipment ke liye pehle waitlist join karta hai, wahi sabse pehle notify kiya jaata hai.
- **Why Persistence Beats In-Memory `LinkedList` / `ConcurrentLinkedQueue`:**
  - Server restart hone par in-memory queue gayab ho jaati hai.
  - Multiple application instances ya parallel worker threads ke beech memory queues out-of-sync ho jaati hain.
  - ProtoPool `V005__rental_bookings.sql` ki MySQL InnoDB table `waitlist_queue` ko persistent queue storage ke roop mein use karta hai, jahan deterministic order `(joined_at ASC, id ASC)` composite index **`idx_waitlist_fifo (equipment_id, status, joined_at, id)`** se guaranteed hai.

---

## 2. Deterministic Ordering & Indexed Operations (`WaitlistQueueRepository.java`)

| Operation | Code Reference | Time Complexity | Space Complexity | Notes |
|---|---|---|---|---|
| **Join Waitlist (`ENQUEUE`)** | `WaitlistService.joinWaitlist` | $O(\log N + B \log B)$ | $O(B)$ | Composite index update + sweep-line availability check ($B$ active bookings) |
| **Queue Position Lookup** | `WaitlistQueueRepository.countWaitingPosition` | $O(\log N + K)$ | $O(1)$ | Index range count on `idx_waitlist_fifo` ($K \le \text{waiting rows for } eq$) |
| **Head-of-Queue Peek (`LIMIT 1`)** | `WaitlistQueueRepository.findFirstWaitingIdsByEquipmentId` | $O(\log N)$ | $O(1)$ | Picks only row #1 (`PageRequest.of(0, 1)`); never loads entire queue into JVM heap |
| **Student Notifications Lookup** | `WaitlistQueueRepository.findNotifiedByStudentId` | $O(\log N + M)$ | $O(M)$ | Covered by `idx_waitlist_student (student_id, status, joined_at)` |
| **Sweep-Line Availability Re-check** | `AvailabilityCalculator.computePeakDemand` | $O(B \log B)$ | $O(B)$ | $2B$ boundary events sorted (`date ASC, delta ASC`) |
| **Reconciliation Sweep (`LIMIT 100`)** | `WaitlistPromotionService.reconcileAndExpireAllAt` | $O(E \cdot (\log N + B \log B))$ | $O(E)$ | Bounded batch over $E \le 100$ equipment IDs per sweep |

---

## 3. Waitlist Lifecycle & Head-of-Line Blocking (`WaitlistLifecycle.java`)

```mermaid
stateDiagram-v2
    [*] --> WAITING: Student joins unavailable dates
    WAITING --> NOTIFIED: Slot opens & head fits
    WAITING --> CANCELLED: Student leaves queue
    WAITING --> EXPIRED: Requested startDate passed
    NOTIFIED --> CONVERTED: Student converts -> PENDING booking
    NOTIFIED --> CANCELLED: Student leaves queue
    NOTIFIED --> EXPIRED: Notification TTL elapsed
    CONVERTED --> [*]
    CANCELLED --> [*]
    EXPIRED --> [*]
```

### Strict FIFO & Head-of-Line Blocking Trade-Off
- **MVP Rule:** Per equipment listing strict FIFO (`idx_waitlist_fifo`) follow hota hai aur ek samay mein **at most 1 active `NOTIFIED` entry** rehti hai.
- **Head-of-Line (HoL) Blocking:** Agar Queue #1 student ne `2` units ke liye wait kiya hai aur sirf `1` unit free hui hai, toh system #2 student (jisne `1` unit maangi hai) ko skip karke aage nahi badhta (#1 unfair starvation se bachta hai).
- **Trade-Off & Future Enhancement:** Throughput badhane ke liye future Phase 5E+ mein date-partitioned sub-queues ya **bounded lookahead promotion** (maximum $k$ positions skip notice) add kiya ja sakta hai jab disjoint `[startDate, endDate)` windows ho.
- **Opportunity vs Reservation Policy:** `NOTIFIED` sirf student ko ek priority-free conversion window (`protopool.waitlist.notification-expiry-hours=12`) deta hai; yeh `EquipmentInventory.availableQuantity` ko block nahi karta aur normal direct bookings ko hold nahi karta. Conversion par `PENDING` booking banti hai jismein owner approval mandatory rehta hai.

---

## 4. Concurrency, Race Conditions & Transaction Safety

1. **Canonical Lock Order (`PESSIMISTIC_WRITE`):**
   $$\texttt{EquipmentListing} \prec \texttt{EquipmentInventory} \prec \texttt{Booking} \prec \texttt{WaitlistEntry}$$
   - Concurrent duplicate joins, parallel scheduler notifications, concurrent conversions, conversion-vs-expiry, aur cancel-vs-notify sabhi operations `READ_COMMITTED` isolation + `EquipmentListing FOR UPDATE` se serialize hote hain — bina JVM `synchronized` par depend kiye.
2. **Post-Commit Notification (`@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)`):**
   - `BookingService.cancelBookingInternal`, `BookingExpiryService.expireSingleBooking`, `InventoryService` (`addStock`, `adjustStock -> AVAILABLE`, `registerAsset` new unit, `finalizeMaintenanceMove -> AVAILABLE`, bulk increase), aur `EquipmentService.status(ACTIVE)` `EquipmentAvailabilityChangedEvent` publish karte hain.
   - Agar outer transaction rollback ho jaaye toh notification **kabhi trigger nahi hoti**. Commit ke baad `WaitlistPromotionService` independent `REQUIRES_NEW` + `READ_COMMITTED` transaction mein queue evaluate karta hai.
3. **Conversion Atomicity (`WaitlistService.convertToBooking`):**
   - Same `@Transactional(isolation = READ_COMMITTED)` mein `WaitlistEntry` (`NOTIFIED -> CONVERTED`) aur `BookingService.createPendingBookingUnderLock(...)` run hote hain. Agar koi doosra booking tab tak capacity le chuka ho (`409 Conflict`), toh poora transaction rollback hota hai aur `WaitlistEntry` galti se `CONVERTED` mark nahi hoti.

---

## 5. Beginner-Friendly Hinglish Summary

- **Waitlist kaise kaam karti hai?** Jab equipment chosen dates ke liye full hota hai, student `POST /api/v1/waitlist` se line mein lag jaata hai (`WAITING`). Queue position SQL index `idx_waitlist_fifo (joined_at ASC, id ASC)` se calculate hoti hai — server restart hone par bhi order safe rehta hai.
- **Notification kab milta hai?** Jab koi confirmed booking cancel hoti hai, maintenance repair complete hota hai, ya stock badhta hai, toh transaction commit hone ke baad (`AFTER_COMMIT`) `WaitlistPromotionService` Queue #1 candidate ke dates par sweep-line run karta hai. Agar capacity fit ho jaaye toh use `NOTIFIED` karke `12h` conversion window milti hai (`GET /api/v1/waitlist/notifications`).
- **Strictly FIFO (No Skipping):** Agar Queue #1 student `2` units maang raha hai aur sirf `1` free hui hai, toh #2 ko skip karke chance nahi diya jaata — isi ko **Head-of-Line Blocking** kehte hain.
- **Double Conversion / Expiry Protection:** Conversion ek atomic transaction mein `PENDING` booking + price snapshot banata hai (`POST /api/v1/waitlist/{id}/convert`). Agar student do baar click kare ya notification expire ho chuki ho, toh clean `409 Conflict` milta hai aur booking dubara nahi banti.

---

## 6. Viva Questions & Answers

1. **Q: Why does `WaitlistQueueRepository` query `LIMIT 1` instead of loading the full queue list into Java?**  
   **A:** Loading all waiting rows scales poorly as $O(N)$ memory and slows down locking. Using composite index `idx_waitlist_fifo (equipment_id, status, joined_at, id)` with `PageRequest.of(0, 1)` gives $O(\log N)$ access to the exact deterministic FIFO head.
2. **Q: What is Head-of-Line (HoL) blocking in FIFO waitlists, and why did ProtoPool accept it in the MVP?**  
   **A:** If the first student requests `qty = 2` (or overlapping unavailable dates) while only `1` unit becomes free, strict FIFO refuses to skip them for student #2 (`qty = 1`). This guarantees strict fairness and prevents starvation of larger/earlier team bookings, while date-partitioned/bounded-lookahead queues remain a clean future enhancement.
3. **Q: Why use `@TransactionalEventListener(phase = AFTER_COMMIT)` before sending notifications?**  
   **A:** Publishing inside an uncommitted transaction could fail on rollback or read uncommitted capacity; `AFTER_COMMIT` runs only after the cancellation/maintenance transaction is durable in MySQL and releases its row locks, then executes promotion in an isolated `REQUIRES_NEW` (`READ_COMMITTED`) transaction.
4. **Q: Does a `NOTIFIED` waitlist entry deduct `EquipmentInventory.availableQuantity` or block direct bookings?**  
   **A:** No. In ProtoPool's Phase 5D MVP, a notification is a conversion opportunity, not a hard hold. When the student calls `/convert`, `BookingService.createPendingBookingUnderLock` re-verifies live availability and creates a standard `PENDING` booking awaiting owner approval.
