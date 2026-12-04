package com.protopool.booking.model;

import com.protopool.equipment.EquipmentListing;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.InventoryStatus;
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
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * Per-unit serialized asset assignment linking physical {@link EquipmentAsset} units to a booking handover.
 */
@Entity
@Table(name = "booking_asset_assignments",
        uniqueConstraints = @UniqueConstraint(name = "uq_baa_booking_asset", columnNames = {"booking_id", "asset_id"}),
        indexes = {
                @Index(name = "idx_baa_asset_active", columnList = "asset_id,returned_at"),
                @Index(name = "idx_baa_booking", columnList = "booking_id,returned_at")
        })
public class BookingAssetAssignment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booking_id", nullable = false)
    private Booking booking;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "equipment_id", nullable = false)
    private EquipmentListing equipment;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "asset_id", nullable = false)
    private EquipmentAsset asset;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assigned_by_user_id", nullable = false)
    private User assignedBy;

    @Column(name = "assigned_at", nullable = false, updatable = false)
    private Instant assignedAt;

    @Column(name = "returned_at")
    private Instant returnedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "return_status", length = 20)
    private InventoryStatus returnStatus;

    @Column(name = "return_condition", length = 16)
    private String returnCondition;

    @Column(name = "inspection_notes", length = 500)
    private String inspectionNotes;

    @Version
    private long version;

    @PrePersist
    protected void onCreate() {
        if (this.assignedAt == null) {
            this.assignedAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public Booking getBooking() {
        return booking;
    }

    public void setBooking(Booking booking) {
        this.booking = booking;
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

    public User getAssignedBy() {
        return assignedBy;
    }

    public void setAssignedBy(User assignedBy) {
        this.assignedBy = assignedBy;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }

    public void setAssignedAt(Instant assignedAt) {
        this.assignedAt = assignedAt;
    }

    public Instant getReturnedAt() {
        return returnedAt;
    }

    public void setReturnedAt(Instant returnedAt) {
        this.returnedAt = returnedAt;
    }

    public InventoryStatus getReturnStatus() {
        return returnStatus;
    }

    public void setReturnStatus(InventoryStatus returnStatus) {
        this.returnStatus = returnStatus;
    }

    public String getReturnCondition() {
        return returnCondition;
    }

    public void setReturnCondition(String returnCondition) {
        this.returnCondition = returnCondition;
    }

    public String getInspectionNotes() {
        return inspectionNotes;
    }

    public void setInspectionNotes(String inspectionNotes) {
        this.inspectionNotes = inspectionNotes;
    }

    public long getVersion() {
        return version;
    }
}
