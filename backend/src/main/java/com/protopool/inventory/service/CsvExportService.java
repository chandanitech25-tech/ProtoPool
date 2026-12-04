package com.protopool.inventory.service;

import com.protopool.inventory.dto.InventoryDtos.InventorySnapshot;
import com.protopool.inventory.model.EquipmentAsset;
import com.protopool.inventory.model.InventoryMovement;
import com.protopool.inventory.model.InventoryStatus;
import com.protopool.inventory.model.MaintenanceRecord;
import com.protopool.inventory.model.MaintenanceStatus;
import com.protopool.inventory.repository.EquipmentAssetRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.inventory.repository.MaintenanceRecordRepository;
import com.protopool.user.model.User;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Authorized, bounded server-side CSV export generator.
 * Enforces UTF-8 output, RFC-4180 CSV escaping, formula-injection sanitization,
 * and zero exposure of private credentials or emails.
 */
@Service
@Transactional(readOnly = true)
public class CsvExportService {

    private static final int STREAM_BATCH_SIZE = 250;
    private static final int MAX_EXPORT_ROWS = 10_000;

    private final InventoryService inventoryService;
    private final EquipmentAssetRepository assetRepository;
    private final InventoryMovementRepository movementRepository;
    private final MaintenanceRecordRepository maintenanceRepository;

    public CsvExportService(
            InventoryService inventoryService,
            EquipmentAssetRepository assetRepository,
            InventoryMovementRepository movementRepository,
            MaintenanceRecordRepository maintenanceRepository
    ) {
        this.inventoryService = inventoryService;
        this.assetRepository = assetRepository;
        this.movementRepository = movementRepository;
        this.maintenanceRepository = maintenanceRepository;
    }

    public StreamingResponseBody exportInventory(String ownerEmail, String query, boolean lowStockOnly) {
        List<InventorySnapshot> snapshots = inventoryService.listOwnerInventories(ownerEmail, query, lowStockOnly);
        return out -> writeCsv(
                out,
                List.of("Equipment ID", "Equipment Name", "Category", "Tracking Mode",
                        "Available", "Reserved", "Issued", "Damaged", "Maintenance", "Retired",
                        "Total Active", "Total Fleet", "Low-Stock Threshold", "Low Stock Alert", "Version", "Updated At"),
                snapshots.stream().limit(MAX_EXPORT_ROWS).map(s -> List.<Object>of(
                        s.equipmentId(), s.equipmentName(), s.categoryName(), s.trackingMode(),
                        s.availableQuantity(), s.reservedQuantity(), s.issuedQuantity(),
                        s.damagedQuantity(), s.maintenanceQuantity(), s.retiredQuantity(),
                        s.totalActiveQuantity(), s.totalQuantity(),
                        s.lowStockThreshold(), s.lowStock() ? "YES" : "NO",
                        s.version(), s.updatedAt() != null ? s.updatedAt().toString() : ""
                )).toList()
        );
    }

    public StreamingResponseBody exportLowStock(String ownerEmail) {
        List<InventorySnapshot> rows = inventoryService.listLowStock(ownerEmail);
        return out -> writeCsv(
                out,
                List.of("Equipment ID", "Equipment Name", "Category", "Tracking Mode",
                        "Available", "Low-Stock Threshold", "Damaged", "Maintenance", "Total Active", "Updated At"),
                rows.stream().limit(MAX_EXPORT_ROWS).map(s -> List.<Object>of(
                        s.equipmentId(), s.equipmentName(), s.categoryName(), s.trackingMode(),
                        s.availableQuantity(), s.lowStockThreshold(), s.damagedQuantity(),
                        s.maintenanceQuantity(), s.totalActiveQuantity(),
                        s.updatedAt() != null ? s.updatedAt().toString() : ""
                )).toList()
        );
    }

    public StreamingResponseBody exportAssets(
            String ownerEmail,
            Long equipmentId,
            InventoryStatus status,
            String query
    ) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        if (equipmentId != null) {
            inventoryService.assertEquipmentOwned(equipmentId, owner.getId());
        }
        String pattern = query == null || query.isBlank() ? null : likePattern(query);

        return out -> {
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
                writeLine(writer, List.of("Asset ID", "Equipment ID", "Equipment Name", "Asset Code",
                        "Serial Number", "Status", "Condition", "Notes", "Version", "Created At", "Updated At"));
                int written = 0;
                int pageNum = 0;
                while (written < MAX_EXPORT_ROWS) {
                    Page<EquipmentAsset> page = assetRepository.searchOwnerAssets(
                            owner.getId(), equipmentId, status, pattern, PageRequest.of(pageNum, STREAM_BATCH_SIZE));
                    for (EquipmentAsset a : page.getContent()) {
                        if (written++ >= MAX_EXPORT_ROWS) break;
                        writeLine(writer, List.of(
                                a.getId(),
                                a.getEquipment().getId(),
                                a.getEquipment().getName(),
                                a.getAssetCode(),
                                emptyIfNull(a.getSerialNumber()),
                                a.getStatus(),
                                a.getCondition(),
                                emptyIfNull(a.getNotes()),
                                a.getVersion(),
                                a.getCreatedAt() != null ? a.getCreatedAt().toString() : "",
                                a.getUpdatedAt() != null ? a.getUpdatedAt().toString() : ""
                        ));
                    }
                    if (!page.hasNext()) break;
                    pageNum++;
                }
                writer.flush();
            }
        };
    }

    public StreamingResponseBody exportMovements(String ownerEmail, Long equipmentId) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        if (equipmentId != null) {
            inventoryService.assertEquipmentOwned(equipmentId, owner.getId());
        }

        return out -> {
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
                writeLine(writer, List.of("Movement ID", "Equipment ID", "Equipment Name", "Asset Code",
                        "Movement Type", "Previous Status", "New Status", "Quantity Delta",
                        "Available After", "Reason", "Performed By", "Created At"));
                int written = 0;
                int pageNum = 0;
                while (written < MAX_EXPORT_ROWS) {
                    Page<InventoryMovement> page = equipmentId != null
                            ? movementRepository.findByEquipmentIdOrderByCreatedAtDescIdDesc(
                                    equipmentId, PageRequest.of(pageNum, STREAM_BATCH_SIZE))
                            : movementRepository.findByEquipmentOwnerIdOrderByCreatedAtDescIdDesc(
                                    owner.getId(), PageRequest.of(pageNum, STREAM_BATCH_SIZE));
                    for (InventoryMovement m : page.getContent()) {
                        if (written++ >= MAX_EXPORT_ROWS) break;
                        writeLine(writer, List.of(
                                m.getId(),
                                m.getEquipment().getId(),
                                m.getEquipment().getName(),
                                m.getAsset() != null ? m.getAsset().getAssetCode() : "",
                                m.getMovementType(),
                                m.getPreviousStatus() != null ? m.getPreviousStatus() : "",
                                m.getNewStatus(),
                                m.getQuantityDelta(),
                                m.getAvailableAfter(),
                                m.getReason(),
                                m.getPerformedBy().getFullName(),
                                m.getCreatedAt() != null ? m.getCreatedAt().toString() : ""
                        ));
                    }
                    if (!page.hasNext()) break;
                    pageNum++;
                }
                writer.flush();
            }
        };
    }

    public StreamingResponseBody exportMaintenance(
            String ownerEmail,
            MaintenanceStatus status,
            Long equipmentId,
            String query
    ) {
        User owner = inventoryService.requireVerifiedCustodian(ownerEmail);
        if (equipmentId != null) {
            inventoryService.assertEquipmentOwned(equipmentId, owner.getId());
        }
        String pattern = query == null || query.isBlank() ? null : likePattern(query);

        return out -> {
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
                writeLine(writer, List.of("Ticket ID", "Equipment ID", "Equipment Name", "Asset Code",
                        "Quantity", "Source Status", "Status", "Condition", "Issue Description",
                        "Cost (INR)", "Resolution Notes", "Reported By", "Completed By",
                        "Reported At", "Started At", "Completed At"));
                int written = 0;
                int pageNum = 0;
                while (written < MAX_EXPORT_ROWS) {
                    Page<MaintenanceRecord> page = maintenanceRepository.searchOwnerRecords(
                            owner.getId(), equipmentId, status, pattern, PageRequest.of(pageNum, STREAM_BATCH_SIZE));
                    for (MaintenanceRecord r : page.getContent()) {
                        if (written++ >= MAX_EXPORT_ROWS) break;
                        writeLine(writer, List.of(
                                r.getId(),
                                r.getEquipment().getId(),
                                r.getEquipment().getName(),
                                r.getAsset() != null ? r.getAsset().getAssetCode() : "",
                                r.getQuantity(),
                                r.getSourceStatus(),
                                r.getStatus(),
                                r.getAsset() != null ? r.getAsset().getCondition() : r.getEquipment().getCondition(),
                                r.getIssueDescription(),
                                r.getMaintenanceCost() != null ? r.getMaintenanceCost() : "",
                                emptyIfNull(r.getResolutionNotes()),
                                r.getReportedBy().getFullName(),
                                r.getCompletedBy() != null ? r.getCompletedBy().getFullName() : "",
                                r.getReportedAt() != null ? r.getReportedAt().toString() : "",
                                r.getStartedAt() != null ? r.getStartedAt().toString() : "",
                                r.getCompletedAt() != null ? r.getCompletedAt().toString() : ""
                        ));
                    }
                    if (!page.hasNext()) break;
                    pageNum++;
                }
                writer.flush();
            }
        };
    }

    /**
     * Neutralizes spreadsheet formula injection triggers ('=', '+', '-', '@', tab, CR)
     * on non-numeric cells and applies RFC-4180 CSV quoting.
     */
    public static String sanitizeCell(Object value) {
        if (value == null) {
            return "\"\"";
        }
        String text = String.valueOf(value)
                .replace("\r\n", " ")
                .replace("\n", " ")
                .replace("\r", " ");
        if (!(value instanceof Number) && !text.isEmpty() && isFormulaTrigger(text.charAt(0))) {
            text = "'" + text;
        }
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    private static boolean isFormulaTrigger(char c) {
        return c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r';
    }

    private static void writeCsv(java.io.OutputStream out, List<String> headers, List<List<Object>> rows)
            throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
            writeLine(writer, headers);
            for (List<Object> row : rows) {
                writeLine(writer, row);
            }
            writer.flush();
        }
    }

    private static void writeLine(BufferedWriter writer, List<?> columns) throws IOException {
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) writer.write(',');
            writer.write(sanitizeCell(columns.get(i)));
        }
        writer.write("\r\n");
    }

    private static String emptyIfNull(String val) {
        return val == null ? "" : val;
    }

    private static String likePattern(String term) {
        return "%" + term.strip().toLowerCase(Locale.ROOT)
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_") + "%";
    }
}
