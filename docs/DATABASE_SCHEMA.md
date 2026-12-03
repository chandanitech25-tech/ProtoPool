# ProtoPool — Database Schema Documentation

The full SQL blueprint lives in [schema.sql](file:///Users/chandanichaurasiya/Desktop/ProtoPool/database/schema.sql).

## Entity Relationship Overview

```mermaid
erDiagram
    USERS ||--o{ EQUIPMENT_ITEMS : owns
    EQUIPMENT_ITEMS ||--o| EQUIPMENT_SPECS : has
    USERS ||--o{ BOOKINGS : borrows
    EQUIPMENT_ITEMS ||--o{ BOOKINGS : reserved_in
    EQUIPMENT_ITEMS ||--o{ CONDITION_LOGS : audited_in
    BOOKINGS ||--o{ CONDITION_LOGS : tracks
    USERS ||--o{ WAITLIST_ENTRIES : joins
    EQUIPMENT_ITEMS ||--o{ WAITLIST_ENTRIES : queues
    USERS ||--o{ PROJECT_BOMS : creates
```

## Key Design Decisions
1. **InnoDB Engine + `utf8mb4`:** Supports ACID transactions, row-level locking for concurrency-safe bookings, and full Unicode text.
2. **Optimistic + Pessimistic Locking:** `bookings.version` supports optimistic concurrency checks while `equipment_items` supports `SELECT ... FOR UPDATE` during slot reservation.
3. **Normalized Hardware Specs (`equipment_specs`):** Separates COA attributes (logic voltage, bus interfaces, max current) from marketplace pricing/inventory for fast compatibility rule evaluation.
4. **Composite Slot Index (`idx_booking_slot`):** Accelerates availability calendar and interval-overlap queries on `(equipment_id, start_date, end_date, status)`.
