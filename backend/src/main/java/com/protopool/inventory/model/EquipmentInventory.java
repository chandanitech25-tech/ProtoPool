package com.protopool.inventory.model;

import com.protopool.equipment.EquipmentListing;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * Single authoritative inventory state ledger for an {@link EquipmentListing}.
 * Total active and total fleet quantities are derived from state buckets to avoid
 * duplicate or inconsistent persisted total fields.
 */
@Entity
@Table(name = "equipment_inventory", indexes = {
        @Index(name = "idx_inv_low_stock", columnList = "available_quantity,low_stock_threshold")
})
@Check(constraints = "available_quantity >= 0 AND reserved_quantity >= 0 AND issued_quantity >= 0 "
        + "AND damaged_quantity >= 0 AND maintenance_quantity >= 0 AND retired_quantity >= 0 "
        + "AND low_stock_threshold >= 0")
public class EquipmentInventory {

    @Id
    @Column(name = "equipment_id")
    private Long equipmentId;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId
    @JoinColumn(name = "equipment_id")
    private EquipmentListing equipment;

    @Column(name = "available_quantity", nullable = false)
    private int availableQuantity;

    @Column(name = "reserved_quantity", nullable = false)
    private int reservedQuantity;

    @Column(name = "issued_quantity", nullable = false)
    private int issuedQuantity;

    @Column(name = "damaged_quantity", nullable = false)
    private int damagedQuantity;

    @Column(name = "maintenance_quantity", nullable = false)
    private int maintenanceQuantity;

    @Column(name = "retired_quantity", nullable = false)
    private int retiredQuantity;

    @Column(name = "low_stock_threshold", nullable = false)
    private int lowStockThreshold = 1;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "tracking_mode", nullable = false, length = 16)
    private TrackingMode trackingMode = TrackingMode.BULK;

    @Version
    private long version;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    protected void touch() {
        this.updatedAt = Instant.now();
        if (this.trackingMode == null) {
            this.trackingMode = TrackingMode.BULK;
        }
    }

    public int getTotalActiveQuantity() {
        return availableQuantity + reservedQuantity + issuedQuantity + damagedQuantity + maintenanceQuantity;
    }

    public int getTotalQuantity() {
        return getTotalActiveQuantity() + retiredQuantity;
    }

    public boolean isLowStock() {
        return availableQuantity <= lowStockThreshold;
    }

    public Long getEquipmentId() {
        return equipmentId;
    }

    public void setEquipmentId(Long equipmentId) {
        this.equipmentId = equipmentId;
    }

    public EquipmentListing getEquipment() {
        return equipment;
    }

    public void setEquipment(EquipmentListing equipment) {
        this.equipment = equipment;
    }

    public int getAvailableQuantity() {
        return availableQuantity;
    }

    public void setAvailableQuantity(int availableQuantity) {
        this.availableQuantity = availableQuantity;
    }

    public int getReservedQuantity() {
        return reservedQuantity;
    }

    public void setReservedQuantity(int reservedQuantity) {
        this.reservedQuantity = reservedQuantity;
    }

    public int getIssuedQuantity() {
        return issuedQuantity;
    }

    public void setIssuedQuantity(int issuedQuantity) {
        this.issuedQuantity = issuedQuantity;
    }

    public int getDamagedQuantity() {
        return damagedQuantity;
    }

    public void setDamagedQuantity(int damagedQuantity) {
        this.damagedQuantity = damagedQuantity;
    }

    public int getMaintenanceQuantity() {
        return maintenanceQuantity;
    }

    public void setMaintenanceQuantity(int maintenanceQuantity) {
        this.maintenanceQuantity = maintenanceQuantity;
    }

    public int getRetiredQuantity() {
        return retiredQuantity;
    }

    public void setRetiredQuantity(int retiredQuantity) {
        this.retiredQuantity = retiredQuantity;
    }

    public int getLowStockThreshold() {
        return lowStockThreshold;
    }

    public void setLowStockThreshold(int lowStockThreshold) {
        this.lowStockThreshold = lowStockThreshold;
    }

    public TrackingMode getTrackingMode() {
        return trackingMode;
    }

    public void setTrackingMode(TrackingMode trackingMode) {
        this.trackingMode = trackingMode;
    }

    public long getVersion() {
        return version;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
