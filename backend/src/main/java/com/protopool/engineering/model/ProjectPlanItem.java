package com.protopool.engineering.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * Line item in a student's saved {@link ProjectPlan}.
 */
@Entity
@Table(name = "project_plan_items", indexes = {
        @Index(name = "idx_pplan_item_plan", columnList = "project_plan_id"),
        @Index(name = "idx_pplan_item_equip", columnList = "equipment_id")
})
public class ProjectPlanItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_plan_id", nullable = false)
    private ProjectPlan projectPlan;

    @Column(name = "component_slot", nullable = false, length = 120)
    private String componentSlot;

    @Column(name = "equipment_id")
    private Long equipmentId;

    @Column(name = "custom_item_name", length = 160)
    private String customItemName;

    @Column(nullable = false)
    private int quantity = 1;

    @Column(name = "required_item", nullable = false)
    private boolean requiredItem = true;

    @Column(name = "unit_daily_rate_snapshot", nullable = false, precision = 12, scale = 2)
    private BigDecimal unitDailyRateSnapshot = BigDecimal.ZERO;

    @Column(name = "unit_deposit_snapshot", nullable = false, precision = 12, scale = 2)
    private BigDecimal unitDepositSnapshot = BigDecimal.ZERO;

    @Column(name = "reference_purchase_price_snapshot", precision = 12, scale = 2)
    private BigDecimal referencePurchasePriceSnapshot;

    @Column(length = 300)
    private String notes;

    public Long getId() { return id; }
    public ProjectPlan getProjectPlan() { return projectPlan; }
    public void setProjectPlan(ProjectPlan projectPlan) { this.projectPlan = projectPlan; }
    public String getComponentSlot() { return componentSlot; }
    public void setComponentSlot(String componentSlot) { this.componentSlot = componentSlot; }
    public Long getEquipmentId() { return equipmentId; }
    public void setEquipmentId(Long equipmentId) { this.equipmentId = equipmentId; }
    public String getCustomItemName() { return customItemName; }
    public void setCustomItemName(String customItemName) { this.customItemName = customItemName; }
    public int getQuantity() { return quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }
    public boolean isRequiredItem() { return requiredItem; }
    public void setRequiredItem(boolean requiredItem) { this.requiredItem = requiredItem; }
    public BigDecimal getUnitDailyRateSnapshot() { return unitDailyRateSnapshot; }
    public void setUnitDailyRateSnapshot(BigDecimal unitDailyRateSnapshot) { this.unitDailyRateSnapshot = unitDailyRateSnapshot; }
    public BigDecimal getUnitDepositSnapshot() { return unitDepositSnapshot; }
    public void setUnitDepositSnapshot(BigDecimal unitDepositSnapshot) { this.unitDepositSnapshot = unitDepositSnapshot; }
    public BigDecimal getReferencePurchasePriceSnapshot() { return referencePurchasePriceSnapshot; }
    public void setReferencePurchasePriceSnapshot(BigDecimal referencePurchasePriceSnapshot) { this.referencePurchasePriceSnapshot = referencePurchasePriceSnapshot; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
}
