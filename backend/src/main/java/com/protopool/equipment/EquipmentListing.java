package com.protopool.equipment;

import com.protopool.user.model.User;
import jakarta.persistence.*;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Entity
@Table(name = "equipment_listings", indexes = {
        @Index(name = "idx_listing_latest", columnList = "status,created_at,id"),
        @Index(name = "idx_listing_price", columnList = "status,daily_rate,id"),
        @Index(name = "idx_listing_category", columnList = "category_id,status,created_at"),
        @Index(name = "idx_listing_owner", columnList = "owner_id,id")
})
@Check(constraints = "quantity > 0 AND daily_rate >= 0 AND (deposit IS NULL OR deposit >= 0) AND (replacement_cost IS NULL OR replacement_cost >= 0)")
public class EquipmentListing {
    public enum Condition { NEW, GOOD, FAIR }
    public enum Status { ACTIVE, INACTIVE }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "owner_id")
    User owner;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "category_id")
    EquipmentCategory category;
    @Column(nullable = false, length = 160)
    String name;
    @Column(length = 100)
    String brand;
    @Column(length = 100)
    String model;
    @Column(nullable = false, length = 3000)
    String description;
    @Column(nullable = false, length = 160)
    String location;
    @Column(nullable = false)
    int quantity;
    @Enumerated(EnumType.STRING) @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "condition_grade", nullable = false, length = 8)
    Condition condition;
    @Column(nullable = false, precision = 12, scale = 2)
    BigDecimal dailyRate;
    @Column(precision = 12, scale = 2)
    BigDecimal deposit;
    @Column(precision = 12, scale = 2)
    BigDecimal replacementCost;
    @Column(length = 100)
    String imageKey;
    @Enumerated(EnumType.STRING) @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 8)
    Status status = Status.ACTIVE;
    @Column(nullable = false)
    boolean sample;
    @Version long version;
    @Column(nullable = false, updatable = false)
    Instant createdAt;
    @Column(nullable = false)
    Instant updatedAt;
    @ElementCollection
    @CollectionTable(name = "equipment_specifications", joinColumns = @JoinColumn(name = "equipment_id"))
    @MapKeyColumn(name = "spec_key", length = 80)
    @Column(name = "spec_value", nullable = false, length = 240)
    @BatchSize(size = 40)
    Map<String,String> specifications = new LinkedHashMap<>();

    @PrePersist void create() { createdAt = updatedAt = Instant.now(); }
    @PreUpdate void update() { updatedAt = Instant.now(); }

    public Long getId() { return id; }
    public User getOwner() { return owner; }
    public EquipmentCategory getCategory() { return category; }
    public String getName() { return name; }
    public String getBrand() { return brand; }
    public String getModel() { return model; }
    public String getDescription() { return description; }
    public String getLocation() { return location; }
    public int getQuantity() { return quantity; }
    public Condition getCondition() { return condition; }
    public Status getStatus() { return status; }
    public BigDecimal getDailyRate() { return dailyRate; }
    public BigDecimal getDeposit() { return deposit; }
    public BigDecimal getReplacementCost() { return replacementCost; }
    public String getImageKey() { return imageKey; }
    public boolean isSample() { return sample; }
    public long getVersion() { return version; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Map<String, String> getSpecifications() { return Map.copyOf(specifications); }

    public void syncAvailableStock(int availableQuantity) {
        this.quantity = Math.max(1, availableQuantity);
        if (availableQuantity <= 0 && this.status == Status.ACTIVE) {
            this.status = Status.INACTIVE;
        }
    }

    /**
     * Synchronizes listing capacity during custody transitions without deactivating
     * an ACTIVE listing simply because all healthy units are temporarily out on rental.
     */
    public void syncCustodyStock(int availableQuantity, int workingCapacity) {
        this.quantity = Math.max(1, Math.max(availableQuantity, workingCapacity));
        if (workingCapacity <= 0 && this.status == Status.ACTIVE) {
            this.status = Status.INACTIVE;
        }
    }
}
