package com.protopool.engineering.dto;

import com.protopool.engineering.model.CompatibilityStatus;
import com.protopool.engineering.model.OptimizerMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Request and response DTOs for Smart Project Builder, DSA Budget Optimizer,
 * COA Hardware Compatibility Checker, and structured equipment specifications.
 */
public final class EngineeringDtos {

    private EngineeringDtos() {}

    public record CoaSpecUpsertRequest(
            @Size(max = 64) String controllerFamily,
            @DecimalMin("0.00") @Digits(integer = 3, fraction = 2) BigDecimal operatingVoltageV,
            @DecimalMin("0.00") @Digits(integer = 3, fraction = 2) BigDecimal supplyVoltageMinV,
            @DecimalMin("0.00") @Digits(integer = 3, fraction = 2) BigDecimal supplyVoltageMaxV,
            @DecimalMin("0.00") @Digits(integer = 2, fraction = 2) BigDecimal logicLevelV,
            @PositiveOrZero Integer currentDrawMa,
            @PositiveOrZero Integer maxOutputCurrentMa,
            @Size(max = 200) String communicationInterfaces,
            @PositiveOrZero Integer gpioPinsRequired,
            @PositiveOrZero Integer gpioPinsAvailable,
            @Size(max = 48) String powerSourceType,
            @Size(max = 48) String motorType,
            @DecimalMin("0.00") @Digits(integer = 3, fraction = 2) BigDecimal driverMaxVoltageV,
            @DecimalMin("0.00") @Digits(integer = 4, fraction = 2) BigDecimal driverMaxCurrentA,
            @Size(max = 80) String connectorType,
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal referencePurchasePriceInr,
            @Size(max = 160) String purchasePriceSource,
            @Size(max = 500) String coaNotes
    ) {}

    public record CoaSpecView(
            Long equipmentId,
            String equipmentName,
            String categoryName,
            boolean hasStructuredCoaSpec,
            String controllerFamily,
            BigDecimal operatingVoltageV,
            BigDecimal supplyVoltageMinV,
            BigDecimal supplyVoltageMaxV,
            BigDecimal logicLevelV,
            Integer currentDrawMa,
            Integer maxOutputCurrentMa,
            List<String> communicationInterfaces,
            Integer gpioPinsRequired,
            Integer gpioPinsAvailable,
            String powerSourceType,
            String motorType,
            BigDecimal driverMaxVoltageV,
            BigDecimal driverMaxCurrentA,
            String connectorType,
            BigDecimal referencePurchasePriceInr,
            String purchasePriceSource,
            String coaNotes,
            List<String> missingSpecFields,
            Instant updatedAt
    ) {}

    public record ProjectTemplateSlot(
            String slotName,
            String preferredCategory,
            List<String> searchKeywords,
            int defaultQuantity,
            boolean required,
            int priorityScore,
            String roleExplanation
    ) {}

    public record ProjectTemplateView(
            String templateKey,
            String title,
            String projectCategory,
            String summary,
            BigDecimal suggestedBudgetInr,
            int defaultRentalDays,
            List<ProjectTemplateSlot> slots
    ) {}

    public record CustomBomRequirement(
            @NotBlank @Size(max = 120) String slotName,
            @Size(max = 100) String preferredCategory,
            @Size(max = 160) String keyword,
            @Min(1) @Max(20) Integer quantity,
            Boolean required,
            @Min(1) @Max(100) Integer priorityScore,
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal userPurchasePriceInr
    ) {}

    public record ProjectGenerateRequest(
            @Size(max = 64) String templateKey,
            @Size(max = 160) String projectTitle,
            @Size(max = 64) String projectCategory,
            @Size(max = 1000) String requirementsNotes,
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal targetBudgetInr,
            @Min(1) @Max(365) Integer rentalDays,
            LocalDate startDate,
            LocalDate endDate,
            Boolean includeDepositsInBudget,
            @Valid @Size(max = 20) List<CustomBomRequirement> customSlots
    ) {}

    public record MatchedEquipmentOption(
            Long equipmentId,
            String equipmentName,
            String categoryName,
            String ownerName,
            String location,
            BigDecimal dailyRate,
            BigDecimal unitDeposit,
            BigDecimal rentalSubtotalForPlan,
            BigDecimal totalWithDepositForPlan,
            BigDecimal referencePurchasePriceInr,
            String purchasePriceSource,
            BigDecimal replacementCostInr,
            Integer availableStock,
            Boolean dateAvailable,
            int matchScore,
            String matchReason
    ) {}

    public record GeneratedBomSlotResult(
            String slotName,
            boolean required,
            int quantity,
            int priorityScore,
            MatchedEquipmentOption recommendedMatch,
            List<MatchedEquipmentOption> alternatives,
            BigDecimal userEnteredPurchasePriceInr,
            boolean unmetSlot,
            String guidanceNote
    ) {}

    public record ProjectCostComparison(
            int rentalDays,
            BigDecimal estimatedRentalSubtotalInr,
            BigDecimal estimatedDepositTotalInr,
            BigDecimal estimatedOutlayWithDepositInr,
            BigDecimal sourcedPurchaseTotalInr,
            int itemsWithPurchaseReferenceCount,
            int totalMatchedItemsCount,
            BigDecimal rentalSavingsVsPurchaseInr,
            String purchaseComparisonNote,
            boolean withinTargetBudget
    ) {}

    public record ProjectGenerateResponse(
            String projectTitle,
            String templateKey,
            String projectCategory,
            String requirementsNotes,
            BigDecimal targetBudgetInr,
            int rentalDays,
            LocalDate startDate,
            LocalDate endDate,
            List<GeneratedBomSlotResult> bomItems,
            ProjectCostComparison costComparison,
            CompatibilityCheckResponse compatibilityPreview
    ) {}

    public record ProjectPlanItemInput(
            @NotBlank @Size(max = 120) String componentSlot,
            Long equipmentId,
            @Size(max = 160) String customItemName,
            @Min(1) @Max(20) Integer quantity,
            Boolean requiredItem,
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal userPurchasePriceInr,
            @Size(max = 300) String notes
    ) {}

    public record SaveProjectPlanRequest(
            @NotBlank @Size(max = 160) String title,
            @Size(max = 64) String templateKey,
            @NotBlank @Size(max = 64) String projectCategory,
            @Size(max = 1000) String requirementsNotes,
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal targetBudgetInr,
            @Min(1) @Max(365) Integer rentalDays,
            LocalDate plannedStartDate,
            LocalDate plannedEndDate,
            OptimizerMode optimizerMode,
            CompatibilityStatus compatibilityStatus,
            @Valid @NotEmpty @Size(max = 30) List<ProjectPlanItemInput> items
    ) {}

    public record ProjectPlanItemView(
            Long id,
            String componentSlot,
            Long equipmentId,
            String equipmentName,
            String categoryName,
            String customItemName,
            int quantity,
            boolean requiredItem,
            BigDecimal unitDailyRateSnapshot,
            BigDecimal unitDepositSnapshot,
            BigDecimal lineRentalSubtotalInr,
            BigDecimal referencePurchasePriceSnapshot,
            String notes
    ) {}

    public record ProjectPlanView(
            Long id,
            Long studentId,
            String title,
            String templateKey,
            String projectCategory,
            String requirementsNotes,
            BigDecimal targetBudgetInr,
            int rentalDays,
            LocalDate plannedStartDate,
            LocalDate plannedEndDate,
            BigDecimal estimatedRentalSubtotal,
            BigDecimal estimatedDepositTotal,
            BigDecimal estimatedPurchaseTotal,
            BigDecimal estimatedSavingsInr,
            OptimizerMode optimizerMode,
            CompatibilityStatus compatibilityStatus,
            List<ProjectPlanItemView> items,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record OptimizerSlotInput(
            @NotBlank @Size(max = 120) String slotName,
            @Size(max = 100) String preferredCategory,
            @Size(max = 160) String keyword,
            @Min(1) @Max(20) Integer quantity,
            Boolean required,
            @Min(1) @Max(100) Integer priorityScore,
            List<Long> candidateEquipmentIds
    ) {}

    public record BudgetOptimizeRequest(
            @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal budgetInr,
            @Min(1) @Max(365) Integer rentalDays,
            LocalDate startDate,
            LocalDate endDate,
            Boolean includeDepositsInBudget,
            @Valid @NotEmpty @Size(max = 20) List<OptimizerSlotInput> slots
    ) {}

    public record OptimizedSelectionItem(
            String slotName,
            boolean required,
            int quantity,
            int priorityScore,
            Long equipmentId,
            String equipmentName,
            String categoryName,
            BigDecimal unitDailyRate,
            BigDecimal rentalCostInr,
            BigDecimal depositInr,
            BigDecimal effectiveBudgetCostInr,
            BigDecimal referencePurchasePriceInr,
            Integer availableStock,
            Boolean dateAvailable
    ) {}

    public record OptimizerAlgorithmResult(
            OptimizerMode mode,
            String algorithmLabel,
            int totalUtilityScore,
            int slotsCoveredCount,
            int requiredSlotsCoveredCount,
            boolean allRequiredCovered,
            BigDecimal totalRentalCostInr,
            BigDecimal totalDepositCostInr,
            BigDecimal totalUpfrontCostInr,
            BigDecimal totalBudgetUsedInr,
            BigDecimal remainingBudgetInr,
            BigDecimal purchaseReferenceTotalInr,
            BigDecimal estimatedSavingsVsPurchaseInr,
            long executionTimeMicros,
            List<OptimizedSelectionItem> selectedItems,
            List<String> uncoveredSlots,
            List<String> missingRequiredSlots,
            List<String> missingOptionalSlots
    ) {}

    public record BudgetOptimizeResponse(
            BigDecimal budgetInr,
            int rentalDays,
            boolean includeDepositsInBudget,
            int discretizationStepInr,
            boolean infeasibleRequiredBudget,
            BigDecimal minimumRequiredSlotsCostInr,
            OptimizerAlgorithmResult dpOptimalResult,
            OptimizerAlgorithmResult greedyHeuristicResult,
            int dpUtilityAdvantageOverGreedy,
            BigDecimal dpSavingsAdvantageInr,
            List<GeneratedBomSlotResult> slotAlternatives,
            String timeComplexityAnalysis,
            String spaceComplexityAnalysis,
            List<String> algorithmicLimitations
    ) {}

    public record AdHocComponentSpec(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 64) String controllerFamily,
            BigDecimal operatingVoltageV,
            BigDecimal supplyVoltageMinV,
            BigDecimal supplyVoltageMaxV,
            BigDecimal logicLevelV,
            Integer currentDrawMa,
            Integer maxOutputCurrentMa,
            List<String> communicationInterfaces,
            Integer gpioPinsRequired,
            Integer gpioPinsAvailable,
            String powerSourceType,
            String motorType,
            BigDecimal driverMaxVoltageV,
            BigDecimal driverMaxCurrentA,
            String connectorType
    ) {}

    public record CompatibilityCheckRequest(
            @Size(max = 25) List<Long> equipmentIds,
            @Valid @Size(max = 25) List<AdHocComponentSpec> customComponents,
            Boolean levelShifterIncluded
    ) {}

    public record CompatibilityRuleFinding(
            String ruleCode,
            String severity,
            String status,
            String title,
            String explanation,
            List<String> affectedComponents
    ) {}

    public record ComponentSpecAudit(
            String componentName,
            Long equipmentId,
            String roleSummary,
            boolean completeCoaMetadata,
            List<String> missingFields
    ) {}

    public record CompatibilityCheckResponse(
            CompatibilityStatus status,
            String summary,
            int totalComponentsChecked,
            int incompatibleCount,
            int insufficientInfoCount,
            int passCount,
            Integer totalGpioRequired,
            Integer totalGpioAvailable,
            Integer totalCurrentDrawMa,
            Integer maxSupplyCurrentMa,
            List<CompatibilityRuleFinding> findings,
            List<ComponentSpecAudit> componentAudits,
            String engineeringDisclaimer
    ) {}
}
