package com.protopool.booking.model;

import com.protopool.equipment.EquipmentListing;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceRecord;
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
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * Mandatory inspection record created atomically when an ISSUED booking is returned.
 * Unique booking constraint ensures duplicate returns cannot create duplicate inspections or repair tickets.
 */
@Entity
@Table(name = "booking_return_inspections",
        uniqueConstraints = @UniqueConstraint(name = "uq_bri_booking", columnNames = "booking_id"),
        indexes = @Index(name = "idx_bri_equipment_time", columnList = "equipment_id,inspected_at"))
@Check(constraints = "returned_quantity > 0 AND good_quantity >= 0 AND damaged_quantity >= 0 "
        + "AND maintenance_quantity >= 0 AND (good_quantity + damaged_quantity + maintenance_quantity) = returned_quantity")
public class BookingReturnInspection {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booking_id", nullable = false)
    private Booking booking;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "equipment_id", nullable = false)
    private EquipmentListing equipment;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "inspected_by_user_id", nullable = false)
    private User inspectedBy;

    @Column(name = "returned_quantity", nullable = false)
    private int returnedQuantity;

    @Column(name = "good_quantity", nullable = false)
    private int goodQuantity;

    @Column(name = "damaged_quantity", nullable = false)
    private int damagedQuantity;

    @Column(name = "maintenance_quantity", nullable = false)
    private int maintenanceQuantity;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "overall_condition", nullable = false, length = 20)
    private ReturnCondition overallCondition;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "target_inventory_status", nullable = false, length = 20)
    private InventoryStatus targetInventoryStatus;

    @Column(name = "inspection_notes", nullable = false, length = 1000)
    private String inspectionNotes;

    @Column(name = "damage_details", length = 1000)
    private String damageDetails;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "maintenance_record_id")
    private MaintenanceRecord maintenanceRecord;

    @Column(name = "inspected_at", nullable = false, updatable = false)
    private Instant inspectedAt;

    @PrePersist
    protected void onCreate() {
        if (this.inspectedAt == null) {
            this.inspectedAt = Instant.now();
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

    public User getInspectedBy() {
        return inspectedBy;
    }

    public void setInspectedBy(User inspectedBy) {
        this.inspectedBy = inspectedBy;
    }

    public int getReturnedQuantity() {
        return returnedQuantity;
    }

    public void setReturnedQuantity(int returnedQuantity) {
        this.returnedQuantity = returnedQuantity;
    }

    public int getGoodQuantity() {
        return goodQuantity;
    }

    public void setGoodQuantity(int goodQuantity) {
        this.goodQuantity = goodQuantity;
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

    public ReturnCondition getOverallCondition() {
        return overallCondition;
    }

    public void setOverallCondition(ReturnCondition overallCondition) {
        this.overallCondition = overallCondition;
    }

    public InventoryStatus getTargetInventoryStatus() {
        return targetInventoryStatus;
    }

    public void setTargetInventoryStatus(InventoryStatus targetInventoryStatus) {
        this.targetInventoryStatus = targetInventoryStatus;
    }

    public String getInspectionNotes() {
        return inspectionNotes;
    }

    public void setInspectionNotes(String inspectionNotes) {
        this.inspectionNotes = inspectionNotes;
    }

    public String getDamageDetails() {
        return damageDetails;
    }

    public void setDamageDetails(String damageDetails) {
        this.damageDetails = damageDetails;
    }

    public MaintenanceRecord getMaintenanceRecord() {
        return maintenanceRecord;
    }

    public void setMaintenanceRecord(MaintenanceRecord maintenanceRecord) {
        this.maintenanceRecord = maintenanceRecord;
    }

    public Instant getInspectedAt() {
        return inspectedAt;
    }

    public void setInspectedAt(Instant inspectedAt) {
        this.inspectedAt = inspectedAt;
    }
}
