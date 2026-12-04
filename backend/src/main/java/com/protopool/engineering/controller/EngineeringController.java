package com.protopool.engineering.controller;

import com.protopool.common.api.ApiResponse;
import com.protopool.engineering.dto.EngineeringDtos.BudgetOptimizeRequest;
import com.protopool.engineering.dto.EngineeringDtos.BudgetOptimizeResponse;
import com.protopool.engineering.dto.EngineeringDtos.CoaSpecUpsertRequest;
import com.protopool.engineering.dto.EngineeringDtos.CoaSpecView;
import com.protopool.engineering.dto.EngineeringDtos.CompatibilityCheckRequest;
import com.protopool.engineering.dto.EngineeringDtos.CompatibilityCheckResponse;
import com.protopool.engineering.dto.EngineeringDtos.ProjectGenerateRequest;
import com.protopool.engineering.dto.EngineeringDtos.ProjectGenerateResponse;
import com.protopool.engineering.dto.EngineeringDtos.ProjectPlanView;
import com.protopool.engineering.dto.EngineeringDtos.ProjectTemplateView;
import com.protopool.engineering.dto.EngineeringDtos.SaveProjectPlanRequest;
import com.protopool.engineering.service.BudgetOptimizerService;
import com.protopool.engineering.service.CoaSpecService;
import com.protopool.engineering.service.CompatibilityService;
import com.protopool.engineering.service.ProjectBuilderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

/**
 * REST endpoints for Smart Project Builder, DSA Budget Optimizer,
 * Hardware Compatibility Checker, and COA Equipment Specifications.
 */
@RestController
@RequestMapping("/api/v1")
public class EngineeringController {

    private final CoaSpecService coaSpecService;
    private final ProjectBuilderService projectBuilderService;
    private final BudgetOptimizerService budgetOptimizerService;
    private final CompatibilityService compatibilityService;

    public EngineeringController(
            CoaSpecService coaSpecService,
            ProjectBuilderService projectBuilderService,
            BudgetOptimizerService budgetOptimizerService,
            CompatibilityService compatibilityService
    ) {
        this.coaSpecService = coaSpecService;
        this.projectBuilderService = projectBuilderService;
        this.budgetOptimizerService = budgetOptimizerService;
        this.compatibilityService = compatibilityService;
    }

    @GetMapping("/equipment/{equipmentId}/coa-specs")
    public ApiResponse<CoaSpecView> getPublicCoaSpecs(
            @PathVariable Long equipmentId,
            Principal principal
    ) {
        String viewer = principal != null ? principal.getName() : null;
        return ApiResponse.ok("COA equipment specifications retrieved.",
                coaSpecService.getPublicCoaSpec(equipmentId, viewer));
    }

    @PutMapping("/owner/equipment/{equipmentId}/coa-specs")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<CoaSpecView> upsertOwnerCoaSpecs(
            @PathVariable Long equipmentId,
            @Valid @RequestBody CoaSpecUpsertRequest request,
            Principal principal
    ) {
        return ApiResponse.ok("Equipment COA specifications updated.",
                coaSpecService.upsertOwnerCoaSpec(equipmentId, principal.getName(), request));
    }

    @GetMapping("/engineering/templates")
    public ApiResponse<List<ProjectTemplateView>> listTemplates() {
        return ApiResponse.ok("Robotics & IoT project templates retrieved.",
                projectBuilderService.listTemplates());
    }

    @PostMapping("/projects/generate")
    public ApiResponse<ProjectGenerateResponse> generateProject(
            @Valid @RequestBody ProjectGenerateRequest request,
            Principal principal
    ) {
        String viewer = principal != null ? principal.getName() : null;
        return ApiResponse.ok("Project BOM and marketplace matches generated.",
                projectBuilderService.generateProjectPlan(request, viewer));
    }

    @PostMapping("/projects/optimize")
    public ApiResponse<BudgetOptimizeResponse> optimizeBudget(
            @Valid @RequestBody BudgetOptimizeRequest request,
            Principal principal
    ) {
        String viewer = principal != null ? principal.getName() : null;
        return ApiResponse.ok("DSA Knapsack DP and Greedy optimization completed.",
                budgetOptimizerService.optimize(request, viewer));
    }

    @PostMapping("/projects/compatibility-check")
    public ApiResponse<CompatibilityCheckResponse> checkCompatibility(
            @Valid @RequestBody CompatibilityCheckRequest request,
            Principal principal
    ) {
        String viewer = principal != null ? principal.getName() : null;
        return ApiResponse.ok("COA hardware compatibility inspection completed.",
                compatibilityService.checkCompatibility(request, viewer));
    }

    @GetMapping("/projects")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<List<ProjectPlanView>> listSavedPlans(Principal principal) {
        return ApiResponse.ok("Saved student project plans retrieved.",
                projectBuilderService.listStudentPlans(principal.getName()));
    }

    @PostMapping("/projects")
    @PreAuthorize("hasRole('STUDENT')")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ProjectPlanView> savePlan(
            @Valid @RequestBody SaveProjectPlanRequest request,
            Principal principal
    ) {
        return ApiResponse.ok("Project plan saved.",
                projectBuilderService.savePlan(request, principal.getName()));
    }

    @GetMapping("/projects/{planId}")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<ProjectPlanView> getPlan(
            @PathVariable Long planId,
            Principal principal
    ) {
        return ApiResponse.ok("Project plan retrieved.",
                projectBuilderService.getStudentPlan(planId, principal.getName()));
    }

    @PutMapping("/projects/{planId}")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<ProjectPlanView> updatePlan(
            @PathVariable Long planId,
            @Valid @RequestBody SaveProjectPlanRequest request,
            Principal principal
    ) {
        return ApiResponse.ok("Project plan updated.",
                projectBuilderService.updatePlan(planId, request, principal.getName()));
    }

    @DeleteMapping("/projects/{planId}")
    @PreAuthorize("hasRole('STUDENT')")
    public ApiResponse<Void> deletePlan(
            @PathVariable Long planId,
            Principal principal
    ) {
        projectBuilderService.deletePlan(planId, principal.getName());
        return ApiResponse.ok("Project plan deleted.", null);
    }
}
