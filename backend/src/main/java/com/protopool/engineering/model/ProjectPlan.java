package com.protopool.engineering.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Persistent student robotics/IoT project plan created in Smart Project Builder.
 */
@Entity
@Table(name = "project_plans", indexes = {
        @Index(name = "idx_pplan_student", columnList = "student_id,updated_at")
})
public class ProjectPlan {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "student_id", nullable = false)
    private Long studentId;

    @Column(nullable = false, length = 160)
    private String title;

    @Column(name = "template_key", length = 64)
    private String templateKey;

    @Column(name = "project_category", nullable = false, length = 64)
    private String projectCategory;

    @Column(name = "requirements_notes", length = 1000)
    private String requirementsNotes;

    @Column(name = "target_budget_inr", nullable = false, precision = 12, scale = 2)
    private BigDecimal targetBudgetInr;

    @Column(name = "rental_days", nullable = false)
    private int rentalDays = 7;

    @Column(name = "planned_start_date")
    private LocalDate plannedStartDate;

    @Column(name = "planned_end_date")
    private LocalDate plannedEndDate;

    @Column(name = "estimated_rental_subtotal", nullable = false, precision = 12, scale = 2)
    private BigDecimal estimatedRentalSubtotal = BigDecimal.ZERO;

    @Column(name = "estimated_deposit_total", nullable = false, precision = 12, scale = 2)
    private BigDecimal estimatedDepositTotal = BigDecimal.ZERO;

    @Column(name = "estimated_purchase_total", precision = 12, scale = 2)
    private BigDecimal estimatedPurchaseTotal;

    @Column(name = "estimated_savings_inr", precision = 12, scale = 2)
    private BigDecimal estimatedSavingsInr;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "optimizer_mode", nullable = false, length = 32)
    private OptimizerMode optimizerMode = OptimizerMode.MANUAL;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "compatibility_status", nullable = false, length = 24)
    private CompatibilityStatus compatibilityStatus = CompatibilityStatus.NOT_CHECKED;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @OneToMany(mappedBy = "projectPlan", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("id ASC")
    private List<ProjectPlanItem> items = new ArrayList<>();

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getStudentId() { return studentId; }
    public void setStudentId(Long studentId) { this.studentId = studentId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getTemplateKey() { return templateKey; }
    public void setTemplateKey(String templateKey) { this.templateKey = templateKey; }
    public String getProjectCategory() { return projectCategory; }
    public void setProjectCategory(String projectCategory) { this.projectCategory = projectCategory; }
    public String getRequirementsNotes() { return requirementsNotes; }
    public void setRequirementsNotes(String requirementsNotes) { this.requirementsNotes = requirementsNotes; }
    public BigDecimal getTargetBudgetInr() { return targetBudgetInr; }
    public void setTargetBudgetInr(BigDecimal targetBudgetInr) { this.targetBudgetInr = targetBudgetInr; }
    public int getRentalDays() { return rentalDays; }
    public void setRentalDays(int rentalDays) { this.rentalDays = rentalDays; }
    public LocalDate getPlannedStartDate() { return plannedStartDate; }
    public void setPlannedStartDate(LocalDate plannedStartDate) { this.plannedStartDate = plannedStartDate; }
    public LocalDate getPlannedEndDate() { return plannedEndDate; }
    public void setPlannedEndDate(LocalDate plannedEndDate) { this.plannedEndDate = plannedEndDate; }
    public BigDecimal getEstimatedRentalSubtotal() { return estimatedRentalSubtotal; }
    public void setEstimatedRentalSubtotal(BigDecimal estimatedRentalSubtotal) { this.estimatedRentalSubtotal = estimatedRentalSubtotal; }
    public BigDecimal getEstimatedDepositTotal() { return estimatedDepositTotal; }
    public void setEstimatedDepositTotal(BigDecimal estimatedDepositTotal) { this.estimatedDepositTotal = estimatedDepositTotal; }
    public BigDecimal getEstimatedPurchaseTotal() { return estimatedPurchaseTotal; }
    public void setEstimatedPurchaseTotal(BigDecimal estimatedPurchaseTotal) { this.estimatedPurchaseTotal = estimatedPurchaseTotal; }
    public BigDecimal getEstimatedSavingsInr() { return estimatedSavingsInr; }
    public void setEstimatedSavingsInr(BigDecimal estimatedSavingsInr) { this.estimatedSavingsInr = estimatedSavingsInr; }
    public OptimizerMode getOptimizerMode() { return optimizerMode; }
    public void setOptimizerMode(OptimizerMode optimizerMode) { this.optimizerMode = optimizerMode; }
    public CompatibilityStatus getCompatibilityStatus() { return compatibilityStatus; }
    public void setCompatibilityStatus(CompatibilityStatus compatibilityStatus) { this.compatibilityStatus = compatibilityStatus; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public List<ProjectPlanItem> getItems() { return items; }
    public void replaceItems(List<ProjectPlanItem> newItems) {
        this.items.clear();
        for (ProjectPlanItem item : newItems) {
            item.setProjectPlan(this);
            this.items.add(item);
        }
    }
}
