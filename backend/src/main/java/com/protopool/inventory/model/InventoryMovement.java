package com.protopool.inventory.model;

import com.protopool.equipment.EquipmentListing;
import com.protopool.user.model.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * Append-only audit trail recording every inventory quantity or asset state transition.
 */
@Entity
@Table(name = "inventory_movements", indexes = {
        @Index(name = "idx_movement_equipment_time", columnList = "equipment_id,created_at,id"),
        @Index(name = "idx_movement_actor", columnList = "performed_by_user_id,created_at")
})
@Check(constraints = "available_after >= 0")
public class InventoryMovement {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "equipment_id", nullable = false)
    private EquipmentListing equipment;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "asset_id")
    private EquipmentAsset asset;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "movement_type", nullable = false, length = 32)
    private MovementType movementType;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "previous_status", length = 20)
    private InventoryStatus previousStatus;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "new_status", nullable = false, length = 20)
    private InventoryStatus newStatus;

    @Column(name = "quantity_delta", nullable = false)
    private int quantityDelta;

    @Column(name = "available_after", nullable = false)
    private int availableAfter;

    @Column(nullable = false, length = 400)
    private String reason;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "performed_by_user_id", nullable = false)
    private User performedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public EquipmentListing getEquipment() {
        return equipment;
    }

    public void setEquipment(EquipmentListing equipment) {
        this.equipment = equipment;
    }

    public EquipmentAsset getAsset() {
        return asset;
    }

    public void setAsset(EquipmentAsset asset) {
        this.asset = asset;
    }

    public MovementType getMovementType() {
        return movementType;
    }

    public void setMovementType(MovementType movementType) {
        this.movementType = movementType;
    }

    public InventoryStatus getPreviousStatus() {
        return previousStatus;
    }

    public void setPreviousStatus(InventoryStatus previousStatus) {
        this.previousStatus = previousStatus;
    }

    public InventoryStatus getNewStatus() {
        return newStatus;
    }

    public void setNewStatus(InventoryStatus newStatus) {
        this.newStatus = newStatus;
    }

    public int getQuantityDelta() {
        return quantityDelta;
    }

    public void setQuantityDelta(int quantityDelta) {
        this.quantityDelta = quantityDelta;
    }

    public int getAvailableAfter() {
        return availableAfter;
    }

    public void setAvailableAfter(int availableAfter) {
        this.availableAfter = availableAfter;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public User getPerformedBy() {
        return performedBy;
    }

    public void setPerformedBy(User performedBy) {
        this.performedBy = performedBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
