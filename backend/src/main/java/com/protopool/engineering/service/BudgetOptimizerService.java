package com.protopool.engineering.service;

import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.service.BookingAvailabilityService;
import com.protopool.common.exception.BadRequestException;
import com.protopool.engineering.dto.EngineeringDtos.BudgetOptimizeRequest;
import com.protopool.engineering.dto.EngineeringDtos.BudgetOptimizeResponse;
import com.protopool.engineering.dto.EngineeringDtos.CoaSpecView;
import com.protopool.engineering.dto.EngineeringDtos.GeneratedBomSlotResult;
import com.protopool.engineering.dto.EngineeringDtos.MatchedEquipmentOption;
import com.protopool.engineering.dto.EngineeringDtos.OptimizedSelectionItem;
import com.protopool.engineering.dto.EngineeringDtos.OptimizerAlgorithmResult;
import com.protopool.engineering.dto.EngineeringDtos.OptimizerSlotInput;
import com.protopool.engineering.model.OptimizerMode;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentService;
import com.protopool.inventory.service.InventoryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * DSA-Based Rental Budget Optimizer executing BOTH:
 * 1) Exact Multiple-Choice 0-1 Knapsack Dynamic Programming over quantized budget capacity, and
 * 2) Greedy value-per-rupee heuristic,
 * connected directly to real marketplace listings, stock, and live date availability.
 */
@Service
@Transactional(readOnly = true)
public class BudgetOptimizerService {

    private static final int MAX_DP_STATES = 2500;
    private static final int REQUIRED_SLOT_BONUS = 1000;

    private final EquipmentService equipmentService;
    private final InventoryService inventoryService;
    private final BookingAvailabilityService availabilityService;
    private final CoaSpecService coaSpecService;

    public BudgetOptimizerService(
            EquipmentService equipmentService,
            InventoryService inventoryService,
            BookingAvailabilityService availabilityService,
            CoaSpecService coaSpecService
    ) {
        this.equipmentService = equipmentService;
        this.inventoryService = inventoryService;
        this.availabilityService = availabilityService;
        this.coaSpecService = coaSpecService;
    }

    public BudgetOptimizeResponse optimize(BudgetOptimizeRequest request, String viewerEmail) {
        int rentalDays = resolveRentalDays(request.rentalDays(), request.startDate(), request.endDate());
        boolean includeDeposits = Boolean.TRUE.equals(request.includeDepositsInBudget());
        BigDecimal budgetInr = request.budgetInr().setScale(2, RoundingMode.HALF_UP);

        List<EquipmentListing> activeListings = equipmentService.listActiveMarketplaceEntities();
        Map<Long, Integer> stockMap = inventoryService.resolveAvailableQuantities(
                activeListings.stream().map(EquipmentListing::getId).toList()
        );
        Map<Long, CoaSpecView> coaMap = coaSpecService.getCoaSpecsByEquipmentIds(activeListings);
        Map<Long, AvailabilityResponse> dateCache = new HashMap<>();

        List<SlotCandidateGroup> slotGroups = new ArrayList<>();
        List<GeneratedBomSlotResult> slotAlternatives = new ArrayList<>();

        for (OptimizerSlotInput slot : request.slots()) {
            int qty = slot.quantity() != null ? slot.quantity() : 1;
            boolean required = slot.required() == null || slot.required();
            int priority = slot.priorityScore() != null ? slot.priorityScore() : (required ? 90 : 50);

            List<CandidateOption> candidates = findCandidatesForSlot(
                    slot, qty, rentalDays, request.startDate(), request.endDate(),
                    includeDeposits, activeListings, stockMap, coaMap, dateCache, viewerEmail
            );

            List<MatchedEquipmentOption> matchedViews = candidates.stream()
                    .limit(5)
                    .map(c -> toMatchedView(c, rentalDays))
                    .toList();

            slotAlternatives.add(new GeneratedBomSlotResult(
                    slot.slotName(),
                    required,
                    qty,
                    priority,
                    matchedViews.isEmpty() ? null : matchedViews.get(0),
                    matchedViews.size() > 1 ? matchedViews.subList(1, matchedViews.size()) : List.of(),
                    null,
                    matchedViews.isEmpty(),
                    matchedViews.isEmpty()
                            ? "No matching active listing with required availability found for slot '" + slot.slotName() + "'."
                            : "Found " + candidates.size() + " eligible listing(s) ranked by slot relevance & price."
            ));

            slotGroups.add(new SlotCandidateGroup(slot.slotName(), required, qty, priority, candidates));
        }

        // Compute minimum cost of mandatory slots so infeasibility is surfaced transparently
        BigDecimal minRequiredCost = BigDecimal.ZERO;
        boolean missingRequiredCandidate = false;
        for (SlotCandidateGroup group : slotGroups) {
            if (!group.required()) continue;
            if (group.candidates().isEmpty()) {
                missingRequiredCandidate = true;
            } else {
                BigDecimal minSlot = group.candidates().stream()
                        .map(CandidateOption::effectiveCostInr)
                        .min(BigDecimal::compareTo)
                        .orElse(BigDecimal.ZERO);
                minRequiredCost = minRequiredCost.add(minSlot);
            }
        }
        boolean infeasibleRequired = missingRequiredCandidate || minRequiredCost.compareTo(budgetInr) > 0;

        int stepInr = computeDiscretizationStep(budgetInr);
        int capacityUnits = (int) Math.max(0L, Math.min(
                MAX_DP_STATES,
                budgetInr.divide(BigDecimal.valueOf(stepInr), 0, RoundingMode.FLOOR).longValue()
        ));

        long dpStartNs = System.nanoTime();
        OptimizerAlgorithmResult dpResult = runMultipleChoiceKnapsackDp(
                slotGroups, capacityUnits, stepInr, budgetInr, infeasibleRequired
        );
        long dpMicros = Math.max(1L, (System.nanoTime() - dpStartNs) / 1000L);
        dpResult = withExecutionMicros(dpResult, dpMicros);

        long greedyStartNs = System.nanoTime();
        OptimizerAlgorithmResult greedyResult = runGreedyHeuristic(slotGroups, budgetInr, infeasibleRequired);
        long greedyMicros = Math.max(1L, (System.nanoTime() - greedyStartNs) / 1000L);
        greedyResult = withExecutionMicros(greedyResult, greedyMicros);

        int utilityAdvantage = dpResult.totalUtilityScore() - greedyResult.totalUtilityScore();
        BigDecimal savingsAdvantage = dpResult.totalUtilityScore() >= greedyResult.totalUtilityScore()
                ? greedyResult.totalBudgetUsedInr().subtract(dpResult.totalBudgetUsedInr()).max(BigDecimal.ZERO)
                : BigDecimal.ZERO;

        int avgK = slotGroups.isEmpty() ? 0 : (int) Math.ceil(slotGroups.stream().mapToInt(g -> g.candidates().size()).average().orElse(0));

        return new BudgetOptimizeResponse(
                budgetInr,
                rentalDays,
                includeDeposits,
                stepInr,
                infeasibleRequired,
                minRequiredCost.setScale(2, RoundingMode.HALF_UP),
                dpResult,
                greedyResult,
                utilityAdvantage,
                savingsAdvantage.setScale(2, RoundingMode.HALF_UP),
                slotAlternatives,
                "DP Multiple-Choice Knapsack: O(M * B_u * K) with M=" + slotGroups.size() + " slots, B_u="
                        + capacityUnits + " budget units (step ₹" + stepInr + "), avg K=" + avgK + " candidates/slot. "
                        + "Greedy Heuristic: O(N log N) over N total candidates.",
                "DP Space: O(M * B_u) table with predecessor backtracking pointers; Greedy Space: O(N + M).",
                List.of(
                        "Multiple-Choice Knapsack DP is exact under the discrete step quantization (₹" + stepInr + "/unit); fractional sub-step paise are rounded up to preserve hard budget safety.",
                        "Greedy value/rupee sorting cannot backtrack across expensive required vs optional combinations, so DP can match or beat Greedy optimality when combinations interact near the budget cap.",
                        "Student purchase savings are calculated strictly across selected items that have an explicit DB reference purchase price; items without a recorded purchase price are excluded from savings totals."
                )
        );
    }

    private OptimizerAlgorithmResult runMultipleChoiceKnapsackDp(
            List<SlotCandidateGroup> groups,
            int capacityUnits,
            int stepInr,
            BigDecimal budgetInr,
            boolean relaxRequiredBonus
    ) {
        int m = groups.size();
        long[][] dp = new long[m + 1][capacityUnits + 1];
        int[][] chosenIdx = new int[m + 1][capacityUnits + 1];
        int[][] prevCap = new int[m + 1][capacityUnits + 1];

        for (int i = 0; i <= m; i++) {
            Arrays.fill(dp[i], Long.MIN_VALUE / 4);
            Arrays.fill(chosenIdx[i], -1);
            Arrays.fill(prevCap[i], -1);
        }
        dp[0][0] = 0;

        for (int i = 1; i <= m; i++) {
            SlotCandidateGroup group = groups.get(i - 1);
            int slotRewardBase = computeEffectiveReward(group, relaxRequiredBonus);

            // Option A: skip this slot (allowed explicitly; mandatory enforcement handled via large bonus)
            for (int w = 0; w <= capacityUnits; w++) {
                if (dp[i - 1][w] > dp[i][w]) {
                    dp[i][w] = dp[i - 1][w];
                    chosenIdx[i][w] = -1;
                    prevCap[i][w] = w;
                }
            }

            // Option B: choose candidate j for slot i (scaled reward balances priority + relevance/cost efficiency)
            for (int j = 0; j < group.candidates().size(); j++) {
                CandidateOption cand = group.candidates().get(j);
                int weightUnits = toCostUnits(cand.effectiveCostInr(), stepInr);
                if (weightUnits > capacityUnits) {
                    continue;
                }
                long itemValue = computeCandidateUtility(group, cand, relaxRequiredBonus);
                for (int w = weightUnits; w <= capacityUnits; w++) {
                    if (dp[i - 1][w - weightUnits] <= Long.MIN_VALUE / 8) continue;
                    long candidateVal = dp[i - 1][w - weightUnits] + itemValue;
                    if (candidateVal > dp[i][w]) {
                        dp[i][w] = candidateVal;
                        chosenIdx[i][w] = j;
                        prevCap[i][w] = w - weightUnits;
                    }
                }
            }
        }

        // Pick best terminal state: highest value, tie-broken by lowest used capacity
        int bestW = 0;
        long bestVal = dp[m][0];
        for (int w = 1; w <= capacityUnits; w++) {
            if (dp[m][w] > bestVal) {
                bestVal = dp[m][w];
                bestW = w;
            }
        }

        List<OptimizedSelectionItem> chosen = new ArrayList<>();
        int curW = bestW;
        for (int i = m; i >= 1; i--) {
            int idx = chosenIdx[i][curW];
            int prev = prevCap[i][curW];
            if (idx >= 0) {
                SlotCandidateGroup g = groups.get(i - 1);
                CandidateOption c = g.candidates().get(idx);
                chosen.add(toSelectedItem(g, c));
            }
            curW = Math.max(0, prev);
        }
        java.util.Collections.reverse(chosen);

        return summarizeSelection(
                OptimizerMode.DP_KNAPSACK,
                "Multiple-Choice 0-1 Knapsack (DP)",
                groups, chosen, budgetInr
        );
    }

    private OptimizerAlgorithmResult runGreedyHeuristic(
            List<SlotCandidateGroup> groups,
            BigDecimal budgetInr,
            boolean relaxRequiredBonus
    ) {
        record ScoredCandidate(int groupIndex, SlotCandidateGroup group, CandidateOption cand, long utility, double ratio) {}

        List<ScoredCandidate> pool = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            SlotCandidateGroup g = groups.get(i);
            for (CandidateOption c : g.candidates()) {
                long utility = computeCandidateUtility(g, c, relaxRequiredBonus);
                double cost = Math.max(1.0, c.effectiveCostInr().doubleValue());
                double ratio = utility / cost;
                pool.add(new ScoredCandidate(i, g, c, utility, ratio));
            }
        }

        pool.sort(Comparator.comparingDouble(ScoredCandidate::ratio).reversed()
                .thenComparing(Comparator.comparingLong(ScoredCandidate::utility).reversed())
                .thenComparing(sc -> sc.cand().effectiveCostInr())
                .thenComparing(sc -> sc.cand().listing().getId()));

        Set<Integer> coveredGroups = new LinkedHashSet<>();
        List<OptimizedSelectionItem> selected = new ArrayList<>();
        BigDecimal used = BigDecimal.ZERO;

        for (ScoredCandidate sc : pool) {
            if (coveredGroups.contains(sc.groupIndex())) continue;
            if (used.add(sc.cand().effectiveCostInr()).compareTo(budgetInr) <= 0) {
                coveredGroups.add(sc.groupIndex());
                selected.add(toSelectedItem(sc.group(), sc.cand()));
                used = used.add(sc.cand().effectiveCostInr());
            }
        }

        return summarizeSelection(
                OptimizerMode.GREEDY,
                "Value-per-Rupee Greedy Heuristic",
                groups, selected, budgetInr
        );
    }

    private OptimizerAlgorithmResult summarizeSelection(
            OptimizerMode mode,
            String label,
            List<SlotCandidateGroup> groups,
            List<OptimizedSelectionItem> chosen,
            BigDecimal budgetInr
    ) {
        int utilityScore = chosen.stream().mapToInt(OptimizedSelectionItem::priorityScore).sum();
        int requiredCovered = (int) chosen.stream().filter(OptimizedSelectionItem::required).count();
        long totalRequired = groups.stream().filter(SlotCandidateGroup::required).count();

        BigDecimal totalRental = chosen.stream()
                .map(OptimizedSelectionItem::rentalCostInr)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalDeposit = chosen.stream()
                .map(OptimizedSelectionItem::depositInr)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalUpfront = totalRental.add(totalDeposit).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalUsed = chosen.stream()
                .map(OptimizedSelectionItem::effectiveBudgetCostInr)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        BigDecimal remaining = budgetInr.subtract(totalUsed).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);

        BigDecimal purchaseRefTotal = BigDecimal.ZERO;
        BigDecimal rentalOnSourcedItems = BigDecimal.ZERO;
        boolean hasAnyPurchaseRef = false;
        for (OptimizedSelectionItem item : chosen) {
            if (item.referencePurchasePriceInr() != null) {
                hasAnyPurchaseRef = true;
                purchaseRefTotal = purchaseRefTotal.add(
                        item.referencePurchasePriceInr().multiply(BigDecimal.valueOf(item.quantity()))
                );
                rentalOnSourcedItems = rentalOnSourcedItems.add(item.rentalCostInr());
            }
        }
        BigDecimal finalPurchaseRef = hasAnyPurchaseRef ? purchaseRefTotal.setScale(2, RoundingMode.HALF_UP) : null;
        BigDecimal savings = hasAnyPurchaseRef
                ? purchaseRefTotal.subtract(rentalOnSourcedItems).setScale(2, RoundingMode.HALF_UP)
                : null;

        Set<String> coveredNames = chosen.stream()
                .map(OptimizedSelectionItem::slotName)
                .collect(java.util.stream.Collectors.toSet());
        List<String> uncovered = new ArrayList<>();
        List<String> missingRequired = new ArrayList<>();
        List<String> missingOptional = new ArrayList<>();
        for (SlotCandidateGroup g : groups) {
            if (!coveredNames.contains(g.slotName())) {
                uncovered.add(g.slotName());
                if (g.required()) {
                    missingRequired.add(g.slotName());
                } else {
                    missingOptional.add(g.slotName());
                }
            }
        }

        return new OptimizerAlgorithmResult(
                mode, label, utilityScore, chosen.size(), requiredCovered,
                requiredCovered == totalRequired,
                totalRental, totalDeposit, totalUpfront, totalUsed, remaining,
                finalPurchaseRef, savings, 0L, chosen, uncovered, missingRequired, missingOptional
        );
    }

    private OptimizerAlgorithmResult withExecutionMicros(OptimizerAlgorithmResult src, long micros) {
        return new OptimizerAlgorithmResult(
                src.mode(), src.algorithmLabel(), src.totalUtilityScore(), src.slotsCoveredCount(),
                src.requiredSlotsCoveredCount(), src.allRequiredCovered(), src.totalRentalCostInr(),
                src.totalDepositCostInr(), src.totalUpfrontCostInr(), src.totalBudgetUsedInr(), src.remainingBudgetInr(),
                src.purchaseReferenceTotalInr(), src.estimatedSavingsVsPurchaseInr(), micros,
                src.selectedItems(), src.uncoveredSlots(), src.missingRequiredSlots(), src.missingOptionalSlots()
        );
    }

    private List<CandidateOption> findCandidatesForSlot(
            OptimizerSlotInput slot,
            int qty,
            int rentalDays,
            LocalDate startDate,
            LocalDate endDate,
            boolean includeDeposits,
            List<EquipmentListing> allActive,
            Map<Long, Integer> stockMap,
            Map<Long, CoaSpecView> coaMap,
            Map<Long, AvailabilityResponse> dateCache,
            String viewerEmail
    ) {
        Set<Long> explicitIds = slot.candidateEquipmentIds() != null
                ? new LinkedHashSet<>(slot.candidateEquipmentIds())
                : Set.of();

        List<String> rawKeywords = slot.keyword() != null && !slot.keyword().isBlank()
                ? List.of(slot.keyword())
                : List.of();

        List<CandidateOption> matched = new ArrayList<>();
        for (EquipmentListing listing : allActive) {
            int stock = stockMap.getOrDefault(listing.getId(), listing.getQuantity());
            if ((startDate == null || endDate == null) && stock < qty) {
                continue;
            }

            CoaSpecView coa = coaMap.get(listing.getId());
            int score;
            String reasonText;

            if (!explicitIds.isEmpty()) {
                if (!explicitIds.contains(listing.getId())) continue;
                score = 60;
                reasonText = "Explicit candidate selection";
            } else {
                SlotMatchingSupport.MatchEvaluation eval = SlotMatchingSupport.evaluate(
                        slot.slotName(), slot.preferredCategory(), rawKeywords, listing, coa
                );
                if (!eval.eligible()) continue;
                score = eval.score();
                reasonText = eval.reason();
            }

            Boolean dateAvailable = null;
            if (startDate != null && endDate != null) {
                AvailabilityResponse avail = dateCache.computeIfAbsent(
                        listing.getId(),
                        id -> availabilityService.checkAvailability(id, startDate, endDate, 1, viewerEmail)
                );
                dateAvailable = avail.availableQuantity() >= qty;
                if (!dateAvailable) {
                    continue;
                }
                score += 15;
            }

            BigDecimal rentalCost = listing.getDailyRate()
                    .multiply(BigDecimal.valueOf(rentalDays))
                    .multiply(BigDecimal.valueOf(qty))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal depositUnit = listing.getDeposit() != null ? listing.getDeposit() : BigDecimal.ZERO;
            BigDecimal depositTotal = depositUnit.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
            BigDecimal effectiveCost = includeDeposits
                    ? rentalCost.add(depositTotal).setScale(2, RoundingMode.HALF_UP)
                    : rentalCost;

            matched.add(new CandidateOption(
                    listing, coa, qty, stock, dateAvailable,
                    rentalCost, depositTotal, effectiveCost, score, reasonText
            ));
        }

        matched.sort(Comparator.comparingInt(CandidateOption::matchScore).reversed()
                .thenComparing(CandidateOption::effectiveCostInr)
                .thenComparing(c -> c.listing().getId()));
        return matched;
    }

    private MatchedEquipmentOption toMatchedView(CandidateOption c, int rentalDays) {
        EquipmentListing l = c.listing();
        CoaSpecView coa = c.coa();
        return new MatchedEquipmentOption(
                l.getId(),
                l.getName(),
                l.getCategory().getName(),
                l.getOwner().getFullName(),
                l.getLocation(),
                l.getDailyRate().setScale(2, RoundingMode.HALF_UP),
                (l.getDeposit() != null ? l.getDeposit() : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP),
                c.rentalCostInr(),
                c.rentalCostInr().add(c.depositTotalInr()).setScale(2, RoundingMode.HALF_UP),
                coa != null ? coa.referencePurchasePriceInr() : null,
                coa != null ? coa.purchasePriceSource() : null,
                l.getReplacementCost(),
                c.availableStock(),
                c.dateAvailable(),
                c.matchScore(),
                c.reason()
        );
    }

    private OptimizedSelectionItem toSelectedItem(SlotCandidateGroup group, CandidateOption c) {
        EquipmentListing l = c.listing();
        return new OptimizedSelectionItem(
                group.slotName(),
                group.required(),
                c.quantity(),
                group.priorityScore(),
                l.getId(),
                l.getName(),
                l.getCategory().getName(),
                l.getDailyRate().setScale(2, RoundingMode.HALF_UP),
                c.rentalCostInr(),
                c.depositTotalInr(),
                c.effectiveCostInr(),
                c.coa() != null ? c.coa().referencePurchasePriceInr() : null,
                c.availableStock(),
                c.dateAvailable()
        );
    }

    private int resolveRentalDays(Integer explicitDays, LocalDate startDate, LocalDate endDate) {
        if (startDate != null || endDate != null) {
            if (startDate == null || endDate == null || !endDate.isAfter(startDate)) {
                throw new BadRequestException("Provide both startDate and endDate with endDate strictly after startDate.");
            }
            return (int) java.time.temporal.ChronoUnit.DAYS.between(startDate, endDate);
        }
        return explicitDays != null ? explicitDays : 7;
    }

    private int computeDiscretizationStep(BigDecimal budgetInr) {
        long raw = budgetInr.setScale(0, RoundingMode.CEILING).longValue();
        if (raw <= MAX_DP_STATES) return 1;
        long step = (long) Math.ceil((double) raw / MAX_DP_STATES);
        return (int) Math.min(Integer.MAX_VALUE, Math.max(10L, step));
    }

    private int toCostUnits(BigDecimal cost, int stepInr) {
        long units = cost.divide(BigDecimal.valueOf(stepInr), 0, RoundingMode.CEILING).longValue();
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, units));
    }

    private long computeCandidateUtility(SlotCandidateGroup group, CandidateOption cand, boolean relaxRequiredBonus) {
        long slotRewardBase = computeEffectiveReward(group, relaxRequiredBonus);
        return (slotRewardBase * 100L) + Math.min(99L, Math.max(0L, cand.matchScore()));
    }

    private int computeEffectiveReward(SlotCandidateGroup group, boolean relaxRequiredBonus) {
        return group.priorityScore() + ((group.required() && !relaxRequiredBonus) ? REQUIRED_SLOT_BONUS : 0);
    }

    private record CandidateOption(
            EquipmentListing listing,
            CoaSpecView coa,
            int quantity,
            int availableStock,
            Boolean dateAvailable,
            BigDecimal rentalCostInr,
            BigDecimal depositTotalInr,
            BigDecimal effectiveCostInr,
            int matchScore,
            String reason
    ) {}

    private record SlotCandidateGroup(
            String slotName,
            boolean required,
            int quantity,
            int priorityScore,
            List<CandidateOption> candidates
    ) {}
}
