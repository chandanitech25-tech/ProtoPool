package com.protopool.inventory.controller;

import com.protopool.common.api.ApiResponse;
import com.protopool.inventory.dto.InventoryDtos.MaintenanceView;
import com.protopool.inventory.dto.InventoryDtos.PagedResult;
import com.protopool.inventory.dto.MaintenanceDtos.CancelMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CompleteMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.CreateMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.MaintenanceSummaryResponse;
import com.protopool.inventory.dto.MaintenanceDtos.RetireMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.StartMaintenanceRequest;
import com.protopool.inventory.dto.MaintenanceDtos.UpdateMaintenanceProgressRequest;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.service.CsvExportService;
import com.protopool.inventory.service.MaintenanceService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

/**
 * REST API endpoints for verified owner and club administrator equipment maintenance workflows.
 */
@RestController
@RequestMapping("/api/v1/owner/maintenance")
@PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
public class MaintenanceController {

    private final MaintenanceService maintenanceService;
    private final CsvExportService csvExportService;

    public MaintenanceController(MaintenanceService maintenanceService, CsvExportService csvExportService) {
        this.maintenanceService = maintenanceService;
        this.csvExportService = csvExportService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<MaintenanceView> create(
            Principal principal,
            @Valid @RequestBody CreateMaintenanceRequest request
    ) {
        return ApiResponse.ok(
                "Maintenance request created",
                maintenanceService.createMaintenanceRequest(principal.getName(), request)
        );
    }

    @GetMapping
    public ApiResponse<PagedResult<MaintenanceView>> list(
            Principal principal,
            @RequestParam(required = false) MaintenanceStatus status,
            @RequestParam(required = false) Long equipmentId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(
                "Maintenance requests",
                maintenanceService.listMaintenanceRequests(principal.getName(), status, equipmentId, q, page, size)
        );
    }

    @GetMapping("/summary")
    public ApiResponse<MaintenanceSummaryResponse> summary(Principal principal) {
        return ApiResponse.ok(
                "Maintenance summary",
                maintenanceService.getMaintenanceSummary(principal.getName())
        );
    }

    @GetMapping("/export")
    public ResponseEntity<StreamingResponseBody> export(
            Principal principal,
            @RequestParam(required = false) MaintenanceStatus status,
            @RequestParam(required = false) Long equipmentId,
            @RequestParam(required = false) String q
    ) {
        return InventoryController.csvResponse(
                "protopool-maintenance.csv",
                csvExportService.exportMaintenance(principal.getName(), status, equipmentId, q)
        );
    }

    @GetMapping("/equipment/{equipmentId}")
    public ApiResponse<PagedResult<MaintenanceView>> equipmentHistory(
            Principal principal,
            @PathVariable Long equipmentId,
            @RequestParam(required = false) MaintenanceStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(
                "Equipment maintenance history",
                maintenanceService.getEquipmentMaintenanceHistory(equipmentId, principal.getName(), status, page, size)
        );
    }

    @GetMapping("/{id}")
    public ApiResponse<MaintenanceView> detail(
            Principal principal,
            @PathVariable Long id
    ) {
        return ApiResponse.ok(
                "Maintenance request details",
                maintenanceService.getMaintenance(id, principal.getName())
        );
    }

    @PostMapping("/{id}/start")
    public ApiResponse<MaintenanceView> start(
            Principal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) StartMaintenanceRequest request
    ) {
        return ApiResponse.ok(
                "Maintenance started",
                maintenanceService.startMaintenance(id, principal.getName(), request)
        );
    }

    @PatchMapping("/{id}/progress")
    public ApiResponse<MaintenanceView> updateProgress(
            Principal principal,
            @PathVariable Long id,
            @Valid @RequestBody UpdateMaintenanceProgressRequest request
    ) {
        return ApiResponse.ok(
                "Maintenance progress updated",
                maintenanceService.updateProgress(id, principal.getName(), request)
        );
    }

    @PostMapping("/{id}/complete")
    public ApiResponse<MaintenanceView> complete(
            Principal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) CompleteMaintenanceRequest request
    ) {
        return ApiResponse.ok(
                "Maintenance completed and stock restored",
                maintenanceService.completeMaintenance(id, principal.getName(), request)
        );
    }

    @PostMapping("/{id}/retire")
    public ApiResponse<MaintenanceView> retire(
            Principal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) RetireMaintenanceRequest request
    ) {
        return ApiResponse.ok(
                "Equipment retired through maintenance",
                maintenanceService.retireFromMaintenance(id, principal.getName(), request)
        );
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<MaintenanceView> cancel(
            Principal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) CancelMaintenanceRequest request
    ) {
        return ApiResponse.ok(
                "Maintenance cancelled and stock restored",
                maintenanceService.cancelMaintenance(id, principal.getName(), request)
        );
    }
}
