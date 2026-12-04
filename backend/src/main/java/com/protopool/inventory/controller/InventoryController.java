package com.protopool.inventory.controller;

import com.protopool.common.api.ApiResponse;
import com.protopool.inventory.dto.InventoryDtos.AddStockRequest;
import com.protopool.inventory.dto.InventoryDtos.AdjustStockRequest;
import com.protopool.inventory.dto.InventoryDtos.AssetView;
import com.protopool.inventory.dto.InventoryDtos.InventoryDetailResponse;
import com.protopool.inventory.dto.InventoryDtos.InventorySnapshot;
import com.protopool.inventory.dto.InventoryDtos.InventorySummaryResponse;
import com.protopool.inventory.dto.InventoryDtos.MovementView;
import com.protopool.inventory.dto.InventoryDtos.PagedResult;
import com.protopool.inventory.dto.InventoryDtos.RegisterAssetRequest;
import com.protopool.inventory.dto.InventoryDtos.UpdateAssetRequest;
import com.protopool.inventory.dto.InventoryDtos.UpdateThresholdRequest;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.service.CsvExportService;
import com.protopool.inventory.service.InventoryService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

/**
 * REST endpoints for verified owner and club administrator inventory management.
 */
@RestController
@RequestMapping("/api/v1/owner/inventory")
@PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
public class InventoryController {

    private final InventoryService inventoryService;
    private final CsvExportService csvExportService;

    public InventoryController(InventoryService inventoryService, CsvExportService csvExportService) {
        this.inventoryService = inventoryService;
        this.csvExportService = csvExportService;
    }

    @GetMapping("/summary")
    public ApiResponse<InventorySummaryResponse> summary(Principal principal) {
        return ApiResponse.ok("Inventory summary", inventoryService.getSummary(principal.getName()));
    }

    @GetMapping
    public ApiResponse<List<InventorySnapshot>> list(
            Principal principal,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean lowStockOnly
    ) {
        return ApiResponse.ok(
                "Equipment inventory",
                inventoryService.listOwnerInventories(principal.getName(), q, lowStockOnly)
        );
    }

    @GetMapping("/low-stock")
    public ApiResponse<List<InventorySnapshot>> lowStock(Principal principal) {
        return ApiResponse.ok("Low-stock equipment", inventoryService.listLowStock(principal.getName()));
    }

    @GetMapping("/movements")
    public ApiResponse<PagedResult<MovementView>> ownerMovements(
            Principal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(
                "Inventory movement history",
                inventoryService.getOwnerMovements(principal.getName(), page, size)
        );
    }

    @GetMapping("/{equipmentId}")
    public ApiResponse<InventoryDetailResponse> detail(
            Principal principal,
            @PathVariable Long equipmentId
    ) {
        return ApiResponse.ok(
                "Equipment stock details",
                inventoryService.getInventoryDetail(equipmentId, principal.getName())
        );
    }

    @PostMapping("/{equipmentId}/stock")
    public ApiResponse<InventorySnapshot> addStock(
            Principal principal,
            @PathVariable Long equipmentId,
            @Valid @RequestBody AddStockRequest request
    ) {
        return ApiResponse.ok(
                "Stock added",
                inventoryService.addStock(equipmentId, principal.getName(), request)
        );
    }

    @PostMapping("/{equipmentId}/adjust")
    public ApiResponse<InventorySnapshot> adjustStock(
            Principal principal,
            @PathVariable Long equipmentId,
            @Valid @RequestBody AdjustStockRequest request
    ) {
        return ApiResponse.ok(
                "Stock status adjusted",
                inventoryService.adjustStock(equipmentId, principal.getName(), request)
        );
    }

    @PatchMapping("/{equipmentId}/threshold")
    public ApiResponse<InventorySnapshot> updateThreshold(
            Principal principal,
            @PathVariable Long equipmentId,
            @Valid @RequestBody UpdateThresholdRequest request
    ) {
        return ApiResponse.ok(
                "Low-stock threshold updated",
                inventoryService.updateThreshold(equipmentId, principal.getName(), request)
        );
    }

    @PostMapping("/{equipmentId}/assets")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AssetView> registerAsset(
            Principal principal,
            @PathVariable Long equipmentId,
            @Valid @RequestBody RegisterAssetRequest request
    ) {
        return ApiResponse.ok(
                "Equipment asset registered",
                inventoryService.registerAsset(equipmentId, principal.getName(), request)
        );
    }

    @GetMapping("/{equipmentId}/assets")
    public ApiResponse<List<AssetView>> listAssets(
            Principal principal,
            @PathVariable Long equipmentId,
            @RequestParam(required = false) InventoryStatus status,
            @RequestParam(required = false) String q
    ) {
        return ApiResponse.ok(
                "Equipment assets",
                inventoryService.listAssets(equipmentId, principal.getName(), status, q)
        );
    }

    @GetMapping("/{equipmentId}/assets/{assetId}")
    public ApiResponse<AssetView> getAsset(
            Principal principal,
            @PathVariable Long equipmentId,
            @PathVariable Long assetId
    ) {
        return ApiResponse.ok(
                "Equipment asset details",
                inventoryService.getAsset(equipmentId, assetId, principal.getName())
        );
    }

    @PutMapping("/{equipmentId}/assets/{assetId}")
    public ApiResponse<AssetView> updateAsset(
            Principal principal,
            @PathVariable Long equipmentId,
            @PathVariable Long assetId,
            @Valid @RequestBody UpdateAssetRequest request
    ) {
        return ApiResponse.ok(
                "Equipment asset updated",
                inventoryService.updateAsset(equipmentId, assetId, principal.getName(), request)
        );
    }

    @GetMapping("/{equipmentId}/movements")
    public ApiResponse<PagedResult<MovementView>> equipmentMovements(
            Principal principal,
            @PathVariable Long equipmentId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(
                "Equipment movement history",
                inventoryService.getEquipmentMovements(equipmentId, principal.getName(), page, size)
        );
    }

    @GetMapping("/export")
    public ResponseEntity<StreamingResponseBody> exportInventory(
            Principal principal,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean lowStockOnly
    ) {
        return csvResponse("protopool-inventory.csv", csvExportService.exportInventory(principal.getName(), q, lowStockOnly));
    }

    @GetMapping("/low-stock/export")
    public ResponseEntity<StreamingResponseBody> exportLowStock(Principal principal) {
        return csvResponse("protopool-low-stock.csv", csvExportService.exportLowStock(principal.getName()));
    }

    @GetMapping("/assets/export")
    public ResponseEntity<StreamingResponseBody> exportAllAssets(
            Principal principal,
            @RequestParam(required = false) Long equipmentId,
            @RequestParam(required = false) InventoryStatus status,
            @RequestParam(required = false) String q
    ) {
        return csvResponse("protopool-assets.csv", csvExportService.exportAssets(principal.getName(), equipmentId, status, q));
    }

    @GetMapping("/{equipmentId}/assets/export")
    public ResponseEntity<StreamingResponseBody> exportEquipmentAssets(
            Principal principal,
            @PathVariable Long equipmentId,
            @RequestParam(required = false) InventoryStatus status,
            @RequestParam(required = false) String q
    ) {
        return csvResponse("protopool-assets-" + equipmentId + ".csv",
                csvExportService.exportAssets(principal.getName(), equipmentId, status, q));
    }

    @GetMapping("/movements/export")
    public ResponseEntity<StreamingResponseBody> exportAllMovements(
            Principal principal,
            @RequestParam(required = false) Long equipmentId
    ) {
        return csvResponse("protopool-movements.csv", csvExportService.exportMovements(principal.getName(), equipmentId));
    }

    @GetMapping("/{equipmentId}/movements/export")
    public ResponseEntity<StreamingResponseBody> exportEquipmentMovements(
            Principal principal,
            @PathVariable Long equipmentId
    ) {
        return csvResponse("protopool-movements-" + equipmentId + ".csv",
                csvExportService.exportMovements(principal.getName(), equipmentId));
    }

    public static ResponseEntity<StreamingResponseBody> csvResponse(String filename, StreamingResponseBody body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename).build());
        headers.setCacheControl(CacheControl.noStore());
        headers.add("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(body, headers, HttpStatus.OK);
    }
}
