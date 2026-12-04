package com.protopool.booking.model;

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
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * Equipment rental booking entity preserving historical monetary snapshots,
 * start-inclusive/end-exclusive dates, lifecycle state, and optimistic version.
 */
@Entity
@Table(name = "bookings",
        uniqueConstraints = @UniqueConstraint(name = "uq_booking_reference", columnNames = "booking_reference"),
        indexes = {
                @Index(name = "idx_booking_avail", columnList = "equipment_id,status,start_date,end_date"),
                @Index(name = "idx_booking_student", columnList = "student_id,status,start_date"),
                @Index(name = "idx_booking_owner", columnList = "owner_id,status,requested_at"),
                @Index(name = "idx_booking_expiry", columnList = "status,expires_at")
        })
@Check(constraints = "requested_quantity > 0 AND rental_days > 0 "
        + "AND daily_rate_snapshot >= 0 AND rental_subtotal >= 0 "
        + "AND refundable_deposit_snapshot >= 0 AND total_estimated_amount >= 0")
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "booking_reference", nullable = false, length = 32)
    private String bookingReference;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "student_id", nullable = false)
    private User student;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false)
    private User owner;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "equipment_id", nullable = false)
    private EquipmentListing equipment;

    @Column(name = "requested_quantity", nullable = false)
    private int requestedQuantity = 1;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Column(name = "rental_days", nullable = false)
    private int rentalDays;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private BookingStatus status = BookingStatus.PENDING;

    @Column(name = "daily_rate_snapshot", nullable = false, precision = 12, scale = 2)
    private BigDecimal dailyRateSnapshot;

    @Column(name = "rental_subtotal", nullable = false, precision = 12, scale = 2)
    private BigDecimal rentalSubtotal;

    @Column(name = "refundable_deposit_snapshot", nullable = false, precision = 12, scale = 2)
    private BigDecimal refundableDepositSnapshot = BigDecimal.ZERO;

    @Column(name = "total_estimated_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalEstimatedAmount;

    @Column(name = "purpose_notes", length = 600)
    private String purposeNotes;

    @Column(name = "cancellation_reason", length = 500)
    private String cancellationReason;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "issued_at")
    private Instant issuedAt;

    @Column(name = "returned_at")
    private Instant returnedAt;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        if (this.requestedAt == null) {
            this.requestedAt = now;
        }
        this.createdAt = now;
        this.updatedAt = now;
        if (this.status == null) {
            this.status = BookingStatus.PENDING;
        }
        if (this.refundableDepositSnapshot == null) {
            this.refundableDepositSnapshot = BigDecimal.ZERO;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getBookingReference() {
        return bookingReference;
    }

    public void setBookingReference(String bookingReference) {
        this.bookingReference = bookingReference;
    }

    public User getStudent() {
        return student;
    }

    public void setStudent(User student) {
        this.student = student;
    }

    public User getOwner() {
        return owner;
    }

    public void setOwner(User owner) {
        this.owner = owner;
    }

    public EquipmentListing getEquipment() {
        return equipment;
    }

    public void setEquipment(EquipmentListing equipment) {
        this.equipment = equipment;
    }

    public int getRequestedQuantity() {
        return requestedQuantity;
    }

    public void setRequestedQuantity(int requestedQuantity) {
        this.requestedQuantity = requestedQuantity;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
    }

    public LocalDate getEndDate() {
        return endDate;
    }

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
    }

    public int getRentalDays() {
        return rentalDays;
    }

    public void setRentalDays(int rentalDays) {
        this.rentalDays = rentalDays;
    }

    public BookingStatus getStatus() {
        return status;
    }

    public void setStatus(BookingStatus status) {
        this.status = status;
    }

    public BigDecimal getDailyRateSnapshot() {
        return dailyRateSnapshot;
    }

    public void setDailyRateSnapshot(BigDecimal dailyRateSnapshot) {
        this.dailyRateSnapshot = dailyRateSnapshot;
    }

    public BigDecimal getRentalSubtotal() {
        return rentalSubtotal;
    }

    public void setRentalSubtotal(BigDecimal rentalSubtotal) {
        this.rentalSubtotal = rentalSubtotal;
    }

    public BigDecimal getRefundableDepositSnapshot() {
        return refundableDepositSnapshot;
    }

    public void setRefundableDepositSnapshot(BigDecimal refundableDepositSnapshot) {
        this.refundableDepositSnapshot = refundableDepositSnapshot;
    }

    public BigDecimal getTotalEstimatedAmount() {
        return totalEstimatedAmount;
    }

    public void setTotalEstimatedAmount(BigDecimal totalEstimatedAmount) {
        this.totalEstimatedAmount = totalEstimatedAmount;
    }

    public String getPurposeNotes() {
        return purposeNotes;
    }

    public void setPurposeNotes(String purposeNotes) {
        this.purposeNotes = purposeNotes;
    }

    public String getCancellationReason() {
        return cancellationReason;
    }

    public void setCancellationReason(String cancellationReason) {
        this.cancellationReason = cancellationReason;
    }

    public Instant getRequestedAt() {
        return requestedAt;
    }

    public void setRequestedAt(Instant requestedAt) {
        this.requestedAt = requestedAt;
    }

    public Instant getApprovedAt() {
        return approvedAt;
    }

    public void setApprovedAt(Instant approvedAt) {
        this.approvedAt = approvedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public void setIssuedAt(Instant issuedAt) {
        this.issuedAt = issuedAt;
    }

    public Instant getReturnedAt() {
        return returnedAt;
    }

    public void setReturnedAt(Instant returnedAt) {
        this.returnedAt = returnedAt;
    }

    public long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
