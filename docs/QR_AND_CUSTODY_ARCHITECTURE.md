# Phase 5G — Secure QR Equipment Custody, Issue/Return & Inspection Architecture

This guide documents **Phase 5G** of ProtoPool — connecting student bookings (`CONFIRMED`) cleanly to physical hardware custody (`ISSUED` → `RETURNED`), local ZXing QR generation & decoding, single-use SHA-256 verification tokens, serialized asset assignment, mandatory return condition inspections, automatic damage maintenance records, and overdue custody tracking.

---

## 1. Equipment Custody State Machine (`BookingLifecycle`)

$$\texttt{PENDING} \longrightarrow \texttt{CONFIRMED} \xrightarrow{\text{QR Pickup Issue}} \texttt{ISSUED} \xrightarrow{\text{QR Return Inspection}} \texttt{RETURNED}$$

- Only verified `OWNER` / `CLUB_ADMIN` owners of the specific equipment listing can perform **`CONFIRMED → ISSUED`** and **`ISSUED → RETURNED`**.
- `ISSUED` rentals **cannot be cancelled** by students or owners; custody must conclude cleanly via return + inspection.
- All return inspections (`BookingReturnInspection`) enforce a `UNIQUE (booking_id)` constraint so duplicate return calls return `409 Conflict` without creating duplicate maintenance tickets.

---

## 2. Cryptographic QR Token & Replay-Prevention Design (`QrCodeService.java`)

1. **Zero-Trust Token Binding:** Tokens (`PPQR1.<base64url(24 random bytes)>`) contain zero passwords, JWTs, phone numbers, or emails.
2. **SHA-256 Hash Storage (`booking_handover_tokens`):** Only the `64`-char hex `SHA-256(token)` digest + redacted `token_hint` (`PPQR1…XXXXXX`) are persisted in MySQL/H2. Raw plaintext tokens are returned once to the authenticated student over TLS/same-origin HTTPS/HTTP and are **never** logged or persisted in `localStorage`.
3. **Purpose & Booking Isolation:** `PICKUP` tokens only unlock pickup previews/issue; `RETURN` tokens only unlock return inspections. Cross-owner verification returns `404 Resource Not Found`.
4. **Local ZXing QR Encoding (`QRCodeWriter`):** PNG QR images (`data:image/png;base64,...`) are rendered in-JVM via `com.google.zxing:core` + `com.google.zxing:javase`—never transmitted to external third-party QR APIs.
5. **Two-Step Explicit Handover (No Auto-Issue):** Scanning/verifying (`POST /api/v1/owner/handover/verify-token`) previews booking + student + assets without changing token status. Consumption happens **atomically** only when the owner clicks **`Confirm & Issue Equipment`** (`POST /issue`) or **`Confirm Return & Inspection`** (`POST /return`).
6. **Regeneration & Replay Prevention:** Generating a fresh token atomically marks prior active tokens `REVOKED`. Redeeming a consumed token fails cleanly with **`409 Conflict`** under `PESSIMISTIC_WRITE` (`findLockedByTokenHash`) + `@Transactional(isolation = Isolation.READ_COMMITTED)`.

---

## 3. Authoritative Inventory Synchronization & Canonical Lock Hierarchy

To prevent AB-BA deadlocks across booking, asset, maintenance, and inventory transactions, all mutations follow one global row-lock order:

$$\texttt{EquipmentListing} \prec \texttt{EquipmentInventory} \prec \texttt{EquipmentAsset (sorted IDs)} \prec \texttt{MaintenanceRecord} \prec \texttt{Booking} \prec \texttt{BookingHandoverToken}$$

- **During Issue (`issueStockUnderLock`):**
  - `available_quantity -= qty`, `issued_quantity += qty`.
  - `listing.syncCustodyStock(available, workingCapacity)` keeps the listing **`ACTIVE`** as long as `workingCapacity = available + reserved + issued > 0` (so students can still reserve future dates on active rentals!).
  - Serialized (`SERIALIZED` / `HYBRID`) assets lock in ascending `asset_id` order, move `AVAILABLE → ISSUED`, and link into `booking_asset_assignments`.
  - Records immutable `InventoryMovement(MovementType.ISSUE)` and `EquipmentCustodyEvent(EQUIPMENT_ISSUED)`.
- **During Mandatory Return Inspection (`returnStockUnderLock`):**
  - Good/Fair units (`goodQuantity`) restore **`ISSUED → AVAILABLE`**, triggering `AFTER_COMMIT` FIFO waitlist evaluation cleanly (`EquipmentAvailabilityChangedEvent`).
  - Damaged units (`DAMAGED` or `PARTIAL_DAMAGE`) move **`ISSUED → MAINTENANCE`** (or `DAMAGED`), automatically create `OPEN` `MaintenanceRecord` tickets via `MaintenanceService.openDamagedReturnMaintenance(...)`, **never** appear as available, and immediately surface shortfall alerts if future `CONFIRMED` bookings are impacted.
- **Overdue Custody Detection:** Any `ISSUED` booking with `endDate < today (Asia/Kolkata)` is flagged overdue on student (`my-bookings.html`, `notifications.html`) and owner (`owner-handover.html`, `/api/v1/owner/handover/overdue`) views, and `AvailabilityCalculator` holds its units across future dates conservatively until physically returned.

---

## 4. Database Migration (`V006__equipment_custody_and_qr.sql`)

Run **privately** as your MySQL administrator before restarting the MySQL profile app with `--spring.jpa.hibernate.ddl-auto=validate`:

```bash
mysql -u root -p protopool < database/migrations/V006__equipment_custody_and_qr.sql
```

Creates 4 additive tables (`13 → 17` tables total, preserving all existing data):
1. `booking_handover_tokens`
2. `booking_asset_assignments`
3. `booking_return_inspections`
4. `equipment_custody_events`

---

## 5. Beginner-Friendly Hinglish Summary & Viva Q&A

- **QR Code sirf ek ID proof nahi, single-use OTP jaisa token hai:** QR ke andar koi password ya student email nahi hota—sirf 192-bit random token hota hai jiska `SHA-256` hash DB me save hota hai. Token use hone par turant `CONSUMED` ho jata hai, isliye dubara scan karne par server `409 Conflict` deta hai.
- **Owner ko bhi login hona zaroori hai:** Agar koi aur user QR scan kar le, toh backend `404` dekar mana kar dega kyunki logged-in user us equipment ka verified owner hona chahiye!
- **Inventory & Maintenance Sync:** Jab hardware student ke paas jaata hai (`CONFIRMED -> ISSUED`), `available` se nikal kar `issued` me jaata hai par listing `ACTIVE` rehti hai taaki future dates book ho sakein. Return par inspection mandatory hai—agar damaged aaya, toh system automatically `MaintenanceRecord` (`OPEN`) banata hai aur damaged units kabhi `AVAILABLE` nahi banne deta!

**Viva Q1: Why store `SHA-256(token)` instead of raw QR tokens in MySQL?**  
**A:** Agar kabhi database backup ya read-replica leak bhi ho jaaye, toh attacker unhashed token padh kar active pickup/return bypass nahi kar sakta—bilkul password/reset-token hashing ki tarah (`QrCodeService.sha256Hex`).

**Viva Q2: Why does scanning a QR code NOT immediately mark equipment as ISSUED?**  
**A:** Two-step verification (`POST /verify-token` → review booking/student/assets → `POST /issue`) ensure karta hai ki owner pehle physical accessories & serial numbers (`ARM-QR-01`) match kare aur galti se scan hone par inventory corrupt na ho.

**Viva Q3: How do you prevent deadlocks when an owner assigns multiple serialized assets (`assetId = 5, 2`) concurrently?**  
**A:** `InventoryService.issueStockUnderLock` pehle `EquipmentListing -> EquipmentInventory` lock karta hai, aur phir selected asset IDs ko `.sorted()` ascending order (`2` phir `5`) me `PESSIMISTIC_WRITE` lock karta hai—isliye do threads kabhi opposite lock order (`AB-BA` cycle) nahi bana sakte!
