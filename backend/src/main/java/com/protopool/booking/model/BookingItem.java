package com.protopool.booking.model;

import com.protopool.equipment.EquipmentListing;
import com.protopool.inventory.model.EquipmentAsset;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Line item within a rental {@link Booking}, preserving extensibility for
 * multi-item project bookings and optional serialized asset assignment.
 */
@Entity
@Table(name = "booking_items", indexes = {
        @Index(name = "idx_bitem_booking", columnList = "booking_id"),
        @Index(name = "idx_bitem_equip", columnList = "equipment_id")
})
@Check(constraints = "quantity > 0 AND daily_rate_snapshot >= 0 AND deposit_snapshot >= 0 AND line_subtotal >= 0")
public class BookingItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booking_id", nullable = false)
    private Booking booking;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "equipment_id", nullable = false)
    private EquipmentListing equipment;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "asset_id")
    private EquipmentAsset asset;

    @Column(nullable = false)
    private int quantity = 1;

    @Column(name = "daily_rate_snapshot", nullable = false, precision = 12, scale = 2)
    private BigDecimal dailyRateSnapshot;

    @Column(name = "deposit_snapshot", nullable = false, precision = 12, scale = 2)
    private BigDecimal depositSnapshot = BigDecimal.ZERO;

    @Column(name = "line_subtotal", nullable = false, precision = 12, scale = 2)
    private BigDecimal lineSubtotal;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
        if (this.depositSnapshot == null) {
            this.depositSnapshot = BigDecimal.ZERO;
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

    public int getQuantity() {
        return quantity;
    }

    public void setQuantity(int quantity) {
        this.quantity = quantity;
    }

    public BigDecimal getDailyRateSnapshot() {
        return dailyRateSnapshot;
    }

    public void setDailyRateSnapshot(BigDecimal dailyRateSnapshot) {
        this.dailyRateSnapshot = dailyRateSnapshot;
    }

    public BigDecimal getDepositSnapshot() {
        return depositSnapshot;
    }

    public void setDepositSnapshot(BigDecimal depositSnapshot) {
        this.depositSnapshot = depositSnapshot;
    }

    public BigDecimal getLineSubtotal() {
        return lineSubtotal;
    }

    public void setLineSubtotal(BigDecimal lineSubtotal) {
        this.lineSubtotal = lineSubtotal;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
