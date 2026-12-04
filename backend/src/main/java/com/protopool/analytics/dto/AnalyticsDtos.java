package com.protopool.analytics.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * Strongly typed DTOs matching the Pandas/NumPy and Java fallback analytics report schema.
 */
public final class AnalyticsDtos {

    private AnalyticsDtos() {}

    public record AnalyticsSummary(
            String engineUsed,
            int totalListings,
            int totalBookings,
            int activeAndCompletedBookings,
            int cancelledOrRejectedBookings,
            int totalUnitDaysRented,
            BigDecimal fleetUtilizationPct,
            BigDecimal estimatedRentalRevenueInr,
            BigDecimal refundableDepositsHeldInr,
            BigDecimal maintenanceExpenditureInr,
            int activeWaitlistCount,
            int convertedWaitlistCount,
            BigDecimal verifiedStudentSavingsInr,
            int bookingsWithPurchaseReference,
            String revenueAccountingDisclaimer,
            String savingsAccountingNote
    ) {}

    public record CategoryDemandMetric(
            String categoryName,
            int listingsCount,
            int bookingsCount,
            int unitDaysRented,
            BigDecimal estimatedRevenueInr,
            BigDecimal utilizationPct
    ) {}

    public record EquipmentPerformanceMetric(
            Long equipmentId,
            String equipmentName,
            String categoryName,
            int workingCapacity,
            int bookingsCount,
            int unitDaysRented,
            int waitlistCount,
            BigDecimal utilizationPct,
            BigDecimal estimatedRevenueInr,
            BigDecimal maintenanceCostInr
    ) {}

    public record DemandHistoryPoint(
            String periodStart,
            int bookingsCount,
            double unitDaysDemand,
            BigDecimal estimatedRevenueInr
    ) {}

    public record DemandProjectionPoint(
            String periodStart,
            double projectedUnitDays,
            double lowerBoundUnitDays,
            double upperBoundUnitDays
    ) {}

    public record DemandForecastSection(
            String status,
            boolean forecastAvailable,
            String modelName,
            int observedWeeks,
            int observedBookings,
            Double weeklyTrendSlopeUnitDays,
            String message,
            List<DemandHistoryPoint> history,
            List<DemandProjectionPoint> projections
    ) {}

    public record OwnerAnalyticsReport(
            String generatedDate,
            AnalyticsSummary summary,
            List<CategoryDemandMetric> categoryDemand,
            List<EquipmentPerformanceMetric> equipmentPerformance,
            DemandForecastSection forecast
    ) {}
}
