package com.protopool.tracking.controller;

import com.protopool.common.api.ApiResponse;
import com.protopool.tracking.dto.TrackingDtos.AssetForensicDetailResponse;
import com.protopool.tracking.dto.TrackingDtos.EquipmentForensicDetailResponse;
import com.protopool.tracking.dto.TrackingDtos.TrackingWorkspaceResponse;
import com.protopool.tracking.service.OwnerTrackingService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

/**
 * REST endpoints for unified Owner / Club Admin Asset & Equipment Tracking.
 */
@RestController
@RequestMapping("/api/v1/owner/tracking")
@PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
public class OwnerTrackingController {

    private final OwnerTrackingService trackingService;

    public OwnerTrackingController(OwnerTrackingService trackingService) {
        this.trackingService = trackingService;
    }

    @GetMapping("/workspace")
    public ApiResponse<TrackingWorkspaceResponse> workspace(
            Principal principal,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long equipmentId
    ) {
        return ApiResponse.ok("Owner asset tracking workspace retrieved.",
                trackingService.getWorkspace(principal.getName(), q, equipmentId));
    }

    @GetMapping("/assets/{assetId}")
    public ApiResponse<AssetForensicDetailResponse> assetDetail(
            @PathVariable Long assetId,
            Principal principal
    ) {
        return ApiResponse.ok("Asset tracking history retrieved.",
                trackingService.getAssetForensicDetail(assetId, principal.getName()));
    }

    @GetMapping("/equipment/{equipmentId}")
    public ApiResponse<EquipmentForensicDetailResponse> equipmentDetail(
            @PathVariable Long equipmentId,
            Principal principal
    ) {
        return ApiResponse.ok("Equipment tracking summary retrieved.",
                trackingService.getEquipmentForensicDetail(equipmentId, principal.getName()));
    }
}
