# ProtoPool — Concurrency Safety, Locking Architecture, DSA Complexity & Viva Guide

> **Tagline:** *"Don't buy innovation. Share it."*  
> **Scope:** Phase 4C — Inventory Concurrency, Thread Safety, MySQL InnoDB Locking, DSA & Algorithm Complexity, and Placement / Viva Preparation.

---

## 1. Why Concurrency & Data Integrity Matter in ProtoPool

In a real hardware-sharing marketplace, multiple requests can arrive at the exact same millisecond:

- Two workshop managers add newly delivered Arduino kits simultaneously (`POST /api/v1/owner/inventory/{id}/stock`).
- Two transactions race for the **last available oscilloscope** (`AVAILABLE -> DAMAGED` vs `AVAILABLE -> MAINTENANCE`).
- Two tabs try to register the same physical tag `SCOPE-01` (`POST /api/v1/owner/inventory/{id}/assets`).
- One tab saves stale equipment metadata (`PUT /api/v1/owner/equipment/{id}`) while another updates stock (`POST /api/v1/owner/inventory/{id}/stock`).

Without concurrency control, databases suffer **lost updates**, **negative stock**, **duplicate assets**, and **deadlocks**. ProtoPool prevents these anomalies using **ACID transactions**, **MySQL InnoDB row-level pessimistic locking (`PESSIMISTIC_WRITE`)**, **JPA `@Version` optimistic locking**, **canonical lock ordering**, and **database unique/check constraints**.

---

## 2. Core Operating Systems, DBMS & Java Concurrency Concepts

### 2.1 Process vs Thread
- **Process:** An independent OS program with its own private virtual memory space, file descriptors, and JVM heap. Example: the running `protopool-backend` Java process (`java -jar ...`) and the `mysqld` server process are separate OS processes.
- **Thread:** A lightweight unit of execution inside a process that **shares the same heap memory** with sibling threads while maintaining its own private call stack and program counter.
  - **In ProtoPool:** Embedded Tomcat spawns worker threads to handle incoming HTTP requests simultaneously inside the single Spring Boot JVM process. In our concurrency tests (`InventoryConcurrencyIntegrationTest`, `MysqlConcurrencyIT`), `ExecutorService` creates a pool of Java threads that issue concurrent HTTP requests.

### 2.2 Multithreading
Running multiple threads concurrently to utilize multi-core CPUs and overlap I/O wait time (network + database queries).
- **Hinglish Samajh:** Ek process ko ek factory samjho, aur threads us factory ke andar kaam karne wale workers hain jo same warehouse (heap memory) share karte hain. Jab 8 users ek sath API hit karte hain, Tomcat 8 worker threads ko parallel run karta hai.

### 2.3 Race Condition
A bug where the final outcome depends on the unpredictable timing/interleaving of two or more threads reading and writing shared state without coordination.
- **Classic Lost Update Bug in Inventory:**
  Suppose stock is `available = 5`:
  1. Thread A reads `available = 5`.
  2. Thread B reads `available = 5` before Thread A writes.
  3. Thread A writes `5 + 2 = 7` and commits.
  4. Thread B writes `5 + 3 = 8` and commits -> **Thread A's `+2` update is silently lost!** Actual should have been `10`.

### 2.4 Critical Section
The section of code that accesses shared mutable state (e.g., reading `availableQuantity`, validating state transitions, updating `EquipmentInventory` & `EquipmentListing.quantity`, and writing an `InventoryMovement` audit row) where concurrent unsynchronized execution causes corruption.

### 2.5 Mutual Exclusion & Synchronization
- **Mutual Exclusion:** Ensuring at most **one** writer holds write permission on a specific logical resource (e.g., a given equipment row) inside its critical section at any moment.
- **IMPORTANT Architectural Distinction (`synchronized` vs Database Row Locks):**
  **Java `synchronized` locks are NOT the same as Database Row Locks (`PESSIMISTIC_WRITE` / `SELECT ... FOR UPDATE`).**
  - Java `synchronized` / `ReentrantLock` only guards threads inside **one single JVM instance**. If ProtoPool later scales horizontally across 2 or 3 backend containers behind a load balancer, JVM `synchronized` blocks on Server A **cannot see** threads running on Server B! Also, locking a service method with `synchronized` globally serializes ALL owners and ALL equipment across the whole app, destroying throughput.
  - **Database row locks (`SELECT ... FOR UPDATE` inside `@Transactional`)** lock only the specific target row(s) in MySQL InnoDB (`equipment_listings` & `equipment_inventory` for `equipment_id = X`). Requests for Equipment #1 and Equipment #2 run **fully in parallel**, while two threads mutating Equipment #1 serialize cleanly at the MySQL row level — even across multiple backend instances!

### 2.6 Deadlock (and How ProtoPool Prevents It)
A **deadlock** occurs when Thread 1 holds Lock $A$ waiting for Lock $B$, while Thread 2 holds Lock $B$ waiting for Lock $A$.
By **Coffman's 4 Conditions**, eliminating **Circular Wait** makes deadlocks impossible.

- **Real Lock-Order Inversion Fixed in Phase 4C:**
  Previously, two code paths touched `equipment_listings` and `equipment_inventory` in opposite orders:
  - `EquipmentService.edit()` locked **`EquipmentListing`** first (`Listings.forOwnerUpdate`), then called `InventoryService.syncBulkAvailableFromListingEdit()`, which locked **`EquipmentInventory`**.
  - `InventoryService.addStock()` / `adjustStock()` locked **`EquipmentInventory`** first (`findLockedForOwner`), and then modified `EquipmentListing` (`syncAvailableStock`), causing Hibernate to wait for an InnoDB exclusive row lock on **`equipment_listings`** at flush time!
  - Order `A -> B` concurrently running against Order `B -> A` creates a classic AB-BA deadlock risk.

- **ProtoPool's Canonical Lock Ordering Fix (`EquipmentListing -> EquipmentInventory -> EquipmentAsset`):**
  In `InventoryService.lockOwnedInventory()` and `InventoryService.updateAsset()`, `InventoryService.lockOwnedListing()` now acquires a `PESSIMISTIC_WRITE` lock on the parent `EquipmentListing` **first**, before acquiring `PESSIMISTIC_WRITE` on `EquipmentInventory`, which precedes `PESSIMISTIC_WRITE` on `EquipmentAsset`:
  $$\text{Lock Order:} \quad \texttt{EquipmentListing} \prec \texttt{EquipmentInventory} \prec \texttt{EquipmentAsset}$$
  Because every mutation acquires locks strictly in ascending hierarchy order on a single `equipmentId` per transaction, circular wait is structurally impossible.

### 2.7 Optimistic Locking vs Pessimistic Locking (Why ProtoPool Combines Both)

| Dimension | Optimistic Locking (`@Version`) | Pessimistic Locking (`PESSIMISTIC_WRITE`) |
|---|---|---|
| **Mechanism** | Adds a `version` column (`@Version`). `UPDATE ... SET ..., version = version + 1 WHERE id = ? AND version = ?`. | Acquires an exclusive DB row lock immediately on read via `SELECT ... FOR UPDATE`. |
| **When Conflict Hits** | Commit/flush fails with `ObjectOptimisticLockingFailureException` (or explicit `version` mismatch -> `409 Conflict`). | Second transaction blocks cleanly until the first commits or rolls back (bounded by lock timeout). |
| **Best Use Case** | Long user think-time (e.g., two browser tabs editing the same form; stale tab must fail fast with `409` instead of overwriting newer edits). | High-frequency, short server mutations like stock increments/decrements where both valid operations should succeed sequentially without lost updates. |
| **ProtoPool Usage** | `expectedVersion` checks on `EquipmentListing`, `EquipmentInventory`, and `EquipmentAsset`, plus JPA `@Version` DB guards mapped to HTTP `409 Conflict` in `GlobalExceptionHandler`. | `lockOwnedListing` -> `findLockedForOwner` -> `findLockedByIdAndEquipmentIdAndOwnerId` inside `@Transactional` mutations. |

### 2.8 Transaction Isolation Levels & ACID Guarantees
- **Atomicity:** In `@Transactional` service methods (`addStock`, `adjustStock`, `registerAsset`), updating `EquipmentInventory`, updating `EquipmentAsset`, syncing `EquipmentListing`, and inserting `InventoryMovement` all happen inside **one database transaction**. If any exception occurs mid-way, Spring rolls back the entire transaction — zero half-saved stock or orphan movements.
- **Consistency:** Enforced by Java business rules (`ALLOWED_TRANSITIONS`, `countInBucket >= delta`), database `CHECK` constraints (`available_quantity >= 0`), and `UNIQUE` constraints (`uq_asset_code`).
- **Isolation:** MySQL InnoDB defaults to `REPEATABLE READ` (and H2 tests verify `READ COMMITTED` / MVCC behavior). Combined with `SELECT ... FOR UPDATE`, writers always read the **latest committed** row version when acquiring the write lock, avoiding snapshot lost-update anomalies.
- **Durability:** Verified in `MysqlPersistenceIT` and `MysqlConcurrencyIT` across real InnoDB commits and packaged JAR restarts.

### 2.9 `ExecutorService` & `CountDownLatch` in Testing
- **`ExecutorService`:** Manages a bounded pool of worker threads (`Executors.newFixedThreadPool(n)`) with `Future<T>.get(timeout, SECONDS)` and `shutdownNow()` inside `finally` blocks.
- **`CountDownLatch`:** Deterministic synchronization barrier (**no fragile `Thread.sleep()` hacks**):
  1. `ready` latch waits until all worker threads have spawned and reached the starting gate.
  2. `start.countDown()` releases all workers at the **exact same instant** to maximize real contention.
  3. `done.await(timeout, SECONDS)` bounds waiting and fails immediately if any deadlock occurs.

---

## 3. Before vs After Code Example (Race Condition -> Thread-Safe Implementation)

### ❌ Before (Unsafe Read-Modify-Write — Vulnerable to Lost Updates & Deadlock)
```java
// ANTI-PATTERN: Non-atomic read without row lock or lock ordering
public void unsafeAddStock(Long equipmentId, int qty) {
    EquipmentInventory inv = inventoryRepository.findById(equipmentId).orElseThrow();
    int current = inv.getAvailableQuantity(); // Thread A & Thread B both read 5!
    inv.setAvailableQuantity(current + qty);  // Thread A writes 7, Thread B overwrites 8 (lost +2!)
    inventoryRepository.save(inv);
}
```

### ✅ After (ProtoPool `InventoryService` — Canonical Lock Order + `@Transactional` + `@Version` + Audit)
```java
@Transactional
public InventorySnapshot addStock(Long equipmentId, String ownerEmail, AddStockRequest request) {
    User owner = requireCustodian(ownerEmail);
    // 1. Canonical parent -> child PESSIMISTIC_WRITE (SELECT ... FOR UPDATE) prevents AB-BA deadlocks
    EquipmentInventory inv = lockOwnedInventory(equipmentId, owner.getId());
    // 2. Optimistic version check catches stale browser form submissions -> 409 Conflict
    checkVersion(inv, request.version());

    // 3. Atomic bucket update + parent listing sync inside single ACID transaction
    inv.setAvailableQuantity(inv.getAvailableQuantity() + request.quantity());
    inv.getEquipment().syncAvailableStock(inv.getAvailableQuantity());

    EquipmentInventory saved = inventoryRepository.saveAndFlush(inv);
    recordMovement(inv.getEquipment(), null, MovementType.ADD_STOCK,
            InventoryStatus.AVAILABLE, InventoryStatus.AVAILABLE,
            request.quantity(), saved.getAvailableQuantity(), request.reason(), owner);
    return InventorySnapshot.from(saved);
}
```
And in `GlobalExceptionHandler`:
- `ObjectOptimisticLockingFailureException` / `OptimisticLockException` -> **HTTP `409 Conflict`**
- `PessimisticLockingFailureException` / `PessimisticLockException` / `LockTimeoutException` -> **HTTP `409 Conflict`**
- `DataIntegrityViolationException` (e.g., simultaneous duplicate `assetCode` hitting `uq_asset_code`) -> **HTTP `409 Conflict`**

---

## 4. DSA & Performance Complexity Analysis (Observed in Codebase)

Let:
- $L$ = number of equipment listings owned by an owner
- $C$ = distinct categories owned by that owner ($C \le 12$, $C \le L$)
- $M$ = total movement ledger rows for an equipment item
- $N$ = page size in marketplace/owner queries ($N \le 100$)

| Operation / Method | Data Structures & Query Pattern Used | Time Complexity | Space Complexity | Why Efficient / N+1 Prevention |
|---|---|---|---|---|
| `InventoryService.getSummary()` | Single `@EntityGraph` join query (`findAllByOwnerId`) + single-pass `LinkedHashMap<String, CategoryBreakdown>` | **$O(L)$** | **$O(L + C)$** | Avoids $L$ lazy queries for listing + category names; deterministic insertion order via `LinkedHashMap`; `HashMap` merge in $O(1)$ amortized time. |
| `InventoryService.resolveAvailableQuantities(ids)` | Batch `IN` query (`findByEquipmentIdIn`) + `HashMap<Long, Integer>` | **$O(N)$** | **$O(N)$** | Replaces $N$ separate SQL lookups inside marketplace browse cards with 1 batch query + $O(1)$ map lookups. |
| `InventoryService.validateTransition(from, to)` | Static `EnumMap<InventoryStatus, Set<InventoryStatus>>` backed by `EnumSet` | **$O(1)$** | **$O(1)$** | `EnumMap` uses an array indexed by enum ordinal; `EnumSet` uses a single 64-bit bitmask (`O(1)` membership test). |
| `InventoryService.getEquipmentMovements()` / `getOwnerMovements()` | Indexed pagination (`PageRequest.of(page, size)`) ordered by `(created_at DESC, id DESC)` | **$O(\log M + N)$** | **$O(N)$** | Uses MySQL composite index instead of scanning or loading all $M$ historical ledger rows into JVM memory. |
| `InventoryService.resolveUniqueAssetCode()` | Case-insensitive indexed lookup (`existsByAssetCodeIgnoreCase`) + bounded 16-attempt `SecureRandom` loop + DB unique index `uq_asset_code` | **$O(1)$ expected** | **$O(1)$** | Constant-length 6-char base-32 token; DB unique constraint guarantees uniqueness even under race conditions. |
| `InventoryService.listOwnerInventories()` / `listLowStock()` | Single `@EntityGraph` query + optional linear string filter & sort | **$O(L \log L)$** (low-stock filtered/sorted) or **$O(L)$** | **$O(L)$** | Single DB round trip; low-stock query filters directly in SQL (`WHERE available_quantity <= low_stock_threshold`). |

---

## 5. Hinglish Quick Summary (Revision Guide)

- **Concurrency kya hai?** Jab multiple users ya threads ek hi time pe shared inventory data read/update karte hain.
- **Lost Update kya hota hai?** Agar Thread A aur Thread B dono `qty = 5` padh lein aur bina lock ke update karein (`5+1` aur `5+2`), toh final `7` save ho jayega instead of `8` — ek update gayab!
- **Row Lock (`PESSIMISTIC_WRITE`) vs Java `synchronized`:** Java `synchronized` sirf ek JVM process ke andar kaam karta hai aur poori method block kar sakta hai. MySQL `SELECT ... FOR UPDATE` sirf us ek specific equipment row ko lock karta hai; baaki equipment listings parallel chalti rehti hain aur multiple backend servers pe bhi safe rehta hai.
- **Deadlock fix kaise kiya?** Pehle `EquipmentService.edit()` (`Listing -> Inventory`) aur `InventoryService.addStock()` (`Inventory -> Listing`) ulte order mein lock le rahe the (circular wait risk). Phase 4C mein humne **strict canonical order (`EquipmentListing -> EquipmentInventory -> EquipmentAsset`)** enforce kar diya so deadlock structurally impossible ho gaya.
- **Summary API fast kyun hai?** `@EntityGraph` se 1 hi SQL query mein equipment + category load hoti hai (N+1 nahi hota), aur `LinkedHashMap` se single loop **$O(L)$** mein category-wise summary ban jaati hai.

---

## 6. Viva & Interview Questions & Answers

1. **Q: Why didn't you simply put `synchronized` on `InventoryService.addStock()`?**  
   **A:** Two reasons: (1) `synchronized` only coordinates threads inside one JVM process, so it breaks if we run multiple application instances behind a load balancer; (2) it locks the entire method globally across *all* owners and equipment items, creating an artificial bottleneck. By using database `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`), MySQL serializes only competing writes to the *same* `equipment_id` while unrelated listings proceed concurrently, and multi-instance deployments remain safe.

2. **Q: Explain how optimistic and pessimistic locking work together in ProtoPool.**  
   **A:** Pessimistic locking (`PESSIMISTIC_WRITE`) serializes concurrent transactions inside the database so two valid additions (`+2` and `+3`) never overwrite each other. Optimistic locking (`@Version` / `expectedVersion`) validates that the client's view of the record hasn't gone stale between page load and form submission — rejecting stale writes cleanly with HTTP `409 Conflict` instead of overwriting newer edits.

3. **Q: What causes a deadlock in SQL databases and how did Phase 4C eliminate it?**  
   **A:** A deadlock requires Coffman's 4 conditions, including **Circular Wait** (Txn 1 locks Table A then waits for Table B; Txn 2 locks Table B then waits for Table A). In ProtoPool, `EquipmentService.edit()` locked `EquipmentListing -> EquipmentInventory`, whereas `InventoryService` previously locked `EquipmentInventory` before flushing `EquipmentListing`. We enforced one global lock hierarchy (`EquipmentListing -> EquipmentInventory -> EquipmentAsset`) in `InventoryService.lockOwnedInventory()` and `updateAsset()`, eliminating circular wait.

4. **Q: Why shouldn't an automated multithreaded concurrency test have `@Transactional` on the JUnit test class?**  
   **A:** Spring's test `@Transactional` binds a single transaction and rollback context to the *test runner thread* and rolls it back at the end. Spawning worker threads in `ExecutorService` means worker threads get separate DB connections that cannot see uncommitted setup rows created inside the test thread's uncommitted transaction, OR tests hide real commit/lock contention. Real concurrency tests must run **without** an outer `@Transactional`, letting each worker commit its own real transaction and cleaning up test records in `@AfterEach` / `finally`.

5. **Q: What happens if two threads both pass `existsByAssetCodeIgnoreCase("PP-101")` at the exact same moment?**  
   **A:** Even before our parent row lock, MySQL enforces the `UNIQUE` constraint `uq_asset_code` (`equipment_assets.asset_code`). In ProtoPool, `registerAsset` also acquires the parent listing & inventory pessimistic write locks first (`O(1)`), serializing registration per equipment, and any cross-equipment `DataIntegrityViolationException` is caught by `GlobalExceptionHandler` and returned cleanly as HTTP `409 Conflict`.

6. **Q: Why do `validateTransition()` and `getSummary()` use `EnumMap` and `LinkedHashMap`?**  
   **A:** `EnumMap` stores allowed state transitions in an internal array indexed by enum ordinal with `EnumSet` bitmasks, giving **$O(1)$** worst-case lookup with minimal memory. `LinkedHashMap` gives **$O(1)$** expected category bucket aggregation in a single **$O(L)$** pass while preserving deterministic iteration order.

7. **Q: Why avoid `Thread.sleep()` in concurrency tests?**  
   **A:** `Thread.sleep()` relies on wall-clock timing assumptions, making tests slow and flaky across slower CI machines while failing to guarantee simultaneous thread execution. Using `CountDownLatch` (`ready` + `start` + `done`) forces all threads to align at a deterministic barrier and begin together, failing fast within a bounded timeout if anything stalls.
