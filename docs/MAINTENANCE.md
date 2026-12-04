# ProtoPool — Equipment Maintenance Management Guide (Phase 4D)

> **Tagline:** *"Don't buy innovation. Share it."*  
> **Scope:** Authoritative maintenance lifecycle, state transitions, INR cost tracking, canonical lock ordering, inventory consistency rules, REST API reference, and viva guide.

---

## 1. Maintenance Lifecycle & Valid State Transitions

Every maintenance ticket tracks either an individual **serialized asset** (`asset_id != NULL`, `quantity = 1`) or **bulk unserialized stock** (`asset_id IS NULL`, `quantity >= 1`) originating from `AVAILABLE` or `DAMAGED` inventory.

```mermaid
stateDiagram-v2
    [*] --> OPEN : POST /api/v1/owner/maintenance
    OPEN --> IN_PROGRESS : POST .../start
    OPEN --> COMPLETED : POST .../complete
    OPEN --> RETIRED : POST .../retire
    OPEN --> CANCELLED : POST .../cancel
    IN_PROGRESS --> COMPLETED : POST .../complete
    IN_PROGRESS --> RETIRED : POST .../retire
    COMPLETED --> [*]
    RETIRED --> [*]
    CANCELLED --> [*]
```

### State Transition Matrix

| From State | Allowed Next States | Inventory Stock Impact | Asset Impact (Serialized) |
|---|---|---|---|
| *(Creation)* | `OPEN` | Moves `quantity` from `sourceStatus` (`AVAILABLE` or `DAMAGED`) -> `MAINTENANCE`; records `MovementType.MAINTENANCE_START` | `status -> MAINTENANCE`, optional `condition_grade` update |
| `OPEN` | `IN_PROGRESS` | None (units remain isolated in `MAINTENANCE`) | Updates `started_at`, optional notes/cost |
| `OPEN`, `IN_PROGRESS` | `OPEN` / `IN_PROGRESS` *(progress update)* | None | Updates notes, INR cost, or condition |
| `OPEN`, `IN_PROGRESS` | `COMPLETED` | Moves `quantity` from `MAINTENANCE` -> `AVAILABLE`; syncs `EquipmentListing`; records `MovementType.MAINTENANCE_COMPLETE` | `status -> AVAILABLE`, optional repaired `condition_grade` |
| `OPEN`, `IN_PROGRESS` | `RETIRED` | Moves `quantity` from `MAINTENANCE` -> `RETIRED`; records `MovementType.RETIRE` | `status -> RETIRED` (permanently retired) |
| `OPEN` *(only)* | `CANCELLED` | Restores `quantity` from `MAINTENANCE` -> `sourceStatus` (`AVAILABLE` or `DAMAGED`); records `MovementType.STOCK_ADJUST` | Restores `status -> sourceStatus` |
| `COMPLETED`, `RETIRED`, `CANCELLED` | *(None — Terminal)* | Blocked (`400 Bad Request` — no repeat completion or double adjustment) | Locked against further maintenance transitions |

> **Why `IN_PROGRESS -> CANCELLED` is blocked:** Once physical repairs/diagnostics begin (`IN_PROGRESS`), parts or labor have been committed, so cancelling mid-repair would corrupt operational history; the ticket must finish as `COMPLETED` (restored to `AVAILABLE`) or `RETIRED` (scrapped).

---

## 2. Database Relationships (Zero New DDL Needed — Reuses `V004`)

Phase 4D reuses the existing MySQL tables from `V004__inventory_management.sql` with `--spring.jpa.hibernate.ddl-auto=validate`:

- **`maintenance_records` -> `equipment_listings` (`equipment_id`):** Links each ticket to its equipment listing (`CASCADE` delete on listing).
- **`maintenance_records` -> `equipment_assets` (`asset_id`, nullable):** Tracks individual serialized hardware units when specified (`SET NULL` fallback); duplicate active tickets (`OPEN`, `IN_PROGRESS`) for the same `asset_id` are rejected (`409 Conflict`).
- **`maintenance_records` -> `users` (`reported_by_user_id`, `completed_by_user_id`):** Tracks responsible authenticated custodian creating and closing/cancelling/retiring the ticket.
- **Check Constraints Reused:** `quantity > 0`, `source_status IN ('AVAILABLE', 'DAMAGED')`, `status IN ('OPEN', 'IN_PROGRESS', 'COMPLETED', 'RETIRED', 'CANCELLED')`, `maintenance_cost IS NULL OR maintenance_cost >= 0`.

---

## 3. REST API Endpoints (`/api/v1/owner/maintenance`)

All endpoints require an authenticated, `ACTIVE`, admin-`VERIFIED` user with role `OWNER` or `CLUB_ADMIN` (enforced by `SecurityConfig`, `@PreAuthorize`, and service-layer custodian & ownership verification). All monetary amounts use `BigDecimal` (`scale = 2`, currency `INR`) and reject negative values (`400 Bad Request`).

| Method & Path | Purpose | Success Status |
|---|---|---|
| `POST /api/v1/owner/maintenance` | Report damage / open maintenance ticket (`OPEN`) & reserve stock in `MAINTENANCE` | `201 Created` |
| `GET /api/v1/owner/maintenance?status=&equipmentId=&q=&page=0&size=20` | Search & filter owner maintenance requests (paginated) | `200 OK` |
| `GET /api/v1/owner/maintenance/{id}` | Retrieve single owned maintenance record details | `200 OK` |
| `GET /api/v1/owner/maintenance/equipment/{equipmentId}?status=&page=0&size=20` | Retrieve per-equipment maintenance history (paginated) | `200 OK` |
| `GET /api/v1/owner/maintenance/summary` | Owner-wide status counts, active maintenance units & total INR spend (`byEquipment` breakdown) | `200 OK` |
| `POST /api/v1/owner/maintenance/{id}/start` | Transition `OPEN -> IN_PROGRESS`, record `startedAt`, optional estimated cost & notes | `200 OK` |
| `PATCH /api/v1/owner/maintenance/{id}/progress` | Update repair notes, interim/estimated cost (`>= 0`), or condition (`OPEN` / `IN_PROGRESS`) | `200 OK` |
| `POST /api/v1/owner/maintenance/{id}/complete` | Finish repair (`COMPLETED`), restore stock to `AVAILABLE`, record actual INR cost & audit ledger | `200 OK` |
| `POST /api/v1/owner/maintenance/{id}/retire` | Permanently retire unrepairable equipment (`RETIRED`), move stock to `RETIRED`, record audit ledger | `200 OK` |
| `POST /api/v1/owner/maintenance/{id}/cancel` | Cancel eligible `OPEN` request (`CANCELLED`) & restore exact `sourceStatus` (`AVAILABLE` / `DAMAGED`) | `200 OK` |

---

## 4. Inventory Consistency & Bypass Protection

1. **`EquipmentInventory` Remains Single Authoritative Source:** Creating, completing, retiring, or cancelling a maintenance record delegates stock updates cleanly to `InventoryService` inside one `@Transactional` boundary.
2. **Rental Isolation:** Units moved to `MAINTENANCE` immediately decrement `available_quantity` (when originating from `AVAILABLE`) and call `EquipmentListing.syncAvailableStock(...)`, keeping maintenance units unavailable for future marketplace bookings.
3. **Anti-Bypass Guard in `POST /api/v1/owner/inventory/{id}/adjust`:**
   - Serialized assets with an `OPEN`/`IN_PROGRESS` `MaintenanceRecord` cannot be manually shifted out of `MAINTENANCE` via `/adjust` (`BadRequestException` `400`).
   - Bulk `MAINTENANCE` stock tied to active `MaintenanceRecord`s (`sumBulkQuantityByEquipmentIdAndStatusIn`) is subtracted from manually adjustable maintenance stock, forcing all active maintenance resolutions through `MaintenanceService`.
4. **Immutable Audit Trail:** Every creation (`MAINTENANCE_START`), completion (`MAINTENANCE_COMPLETE`), retirement (`RETIRE`), and cancellation restore (`STOCK_ADJUST`) appends an immutable row to `inventory_movements`.

---

## 5. Transaction & Canonical Lock-Ordering Strategy

To preserve deadlock freedom from Phase 4C across all concurrent equipment, inventory, and maintenance operations, ProtoPool enforces one strict total lock hierarchy per `equipmentId`:

$$\texttt{EquipmentListing} \prec \texttt{EquipmentInventory} \prec \texttt{EquipmentAsset} \prec \texttt{MaintenanceRecord}$$

### Why `findLockTargetByIdAndOwnerId` Avoids Deadlocks & Stale Cache Reads
- Endpoints taking a maintenance `{id}` (like `/complete` or `/cancel`) first run an unlocked scalar projection query `findLockTargetByIdAndOwnerId(id, ownerId)` to resolve `(equipmentId, assetId)` and verify ownership (`404` if unowned).
- Because only scalar IDs are read (no `MaintenanceRecord` entity loaded into Hibernate's L1 cache yet), `MaintenanceService` then acquires `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) in canonical order: `EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord`.
- Thus `create`, `start`, `progress`, `complete`, `retire`, `cancel`, `InventoryService.adjustStock`, and `EquipmentService.edit` **all acquire locks in identical ascending order**, preventing AB-BA deadlocks even under heavy concurrent contention.
- Optional `@Version` (`expectedVersion`) catches stale browser form submissions with HTTP `409 Conflict` via `GlobalExceptionHandler`.

---

## 6. Hinglish Explanation (Beginner-Friendly)

- **Maintenance workflow kaise kaam karta hai?**
  1. Jab koi equipment kharab hota hai (`AVAILABLE` ya `DAMAGED`), owner `POST /api/v1/owner/maintenance` se ticket banata hai (`OPEN`). Isi transaction mein wo unit `MAINTENANCE` bucket mein move ho jaati hai taaki koi student use rent na kar sake.
  2. Mechanic/owner kaam shuru karta hai toh `/start` (`IN_PROGRESS`), aur beech ke repair notes/kharcha `/progress` se update karta hai.
  3. Agar equipment theek ho jaaye toh `/complete` (`COMPLETED`): stock wapas `AVAILABLE` ho jaata hai aur final repair cost (INR mein) save hoti hai.
  4. Agar equipment repair layak na bache toh `/retire` (`RETIRED`), aur agar kaam shuru hone se pehle (`OPEN` mein) false alarm nikle toh `/cancel` (`CANCELLED`) — jo exact purana status (`AVAILABLE` ya `DAMAGED`) wapas restore karta hai!
- **Bypass protection kyun zaroori hai?**
  Agar koi galti se normal inventory adjust API se `MAINTENANCE -> AVAILABLE` kar de jab maintenance ticket abhi chal raha hai, toh stock aur ticket mismatch ho jayenge. Isliye Phase 4D mein `/adjust` active maintenance units ko block karta hai.
- **Database lock order:**
  Chahe listing edit ho, stock adjust ho, ya maintenance complete/cancel ho — hamesha pehle `EquipmentListing`, phir `EquipmentInventory`, phir `EquipmentAsset`, aur aakhir mein `MaintenanceRecord` par `PESSIMISTIC_WRITE` lock liya jaata hai, isliye deadlock nahi hota.

---

## 7. Viva & Interview Questions & Answers

1. **Q: Why does creating a `MaintenanceRecord` move stock into `MAINTENANCE` immediately instead of waiting for `COMPLETED`?**  
   **A:** Moving stock at ticket creation atomically isolates faulty units from `available_quantity`, preventing students from booking broken hardware while preserving total active count and recording a clean `MAINTENANCE_START` audit trail.

2. **Q: Why does cancelling an `OPEN` maintenance request check `sourceStatus` instead of blindly putting units back into `AVAILABLE`?**  
   **A:** Because a ticket might have been opened for already-`DAMAGED` units (`DAMAGED -> MAINTENANCE`). Restoring blindly to `AVAILABLE` would leak broken equipment onto the marketplace. `source_status` preserves exact provenance so cancellation returns units cleanly to `DAMAGED` or `AVAILABLE`.

3. **Q: How did you prevent deadlocks between `/inventory/{id}/adjust` (which takes `equipmentId`) and `/maintenance/{id}/complete` (which takes `maintenanceId`)?**  
   **A:** Both flows resolve `equipmentId` first (via an unlocked scalar projection query in `MaintenanceService`) and acquire `PESSIMISTIC_WRITE` locks in identical canonical hierarchy: `EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord`.

4. **Q: Why use a scalar projection `findLockTargetByIdAndOwnerId` instead of loading `MaintenanceRecord` first?**  
   **A:** Loading the JPA entity unlocked before acquiring the `EquipmentListing` lock would cache stale field values (`status`, `version`) in Hibernate's first-level persistence context. Fetching only `(equipmentId, assetId)` leaves the L1 cache empty so `findLockedByIdAndOwnerId` fetches the latest committed `MaintenanceRecord` state after parent locks are held.

5. **Q: What prevents double stock increments if two administrators click "Complete Repair" at the same instant?**  
   **A:** Both HTTP threads queue on the parent row lock (`EquipmentListing -> ... -> MaintenanceRecord`). The first commits `status = COMPLETED` and increments `AVAILABLE`. The second immediately sees `status == COMPLETED` and rejects with `400 Bad Request` (and if stale `version` was sent, `409 Conflict`), ensuring single execution and idempotent ledger state.
