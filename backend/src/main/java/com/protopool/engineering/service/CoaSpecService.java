package com.protopool.engineering.service;

import com.protopool.engineering.dto.EngineeringDtos.CoaSpecUpsertRequest;
import com.protopool.engineering.dto.EngineeringDtos.CoaSpecView;
import com.protopool.engineering.model.EquipmentCoaSpec;
import com.protopool.engineering.repository.EquipmentCoaSpecRepository;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Manages optional structured COA/electrical specifications for equipment listings.
 * Explicitly separates recorded specs from missing metadata and never fabricates values.
 */
@Service
@Transactional(readOnly = true)
public class CoaSpecService {

    private final EquipmentCoaSpecRepository coaSpecRepository;
    private final EquipmentService equipmentService;

    public CoaSpecService(EquipmentCoaSpecRepository coaSpecRepository, EquipmentService equipmentService) {
        this.coaSpecRepository = coaSpecRepository;
        this.equipmentService = equipmentService;
    }

    public CoaSpecView getPublicCoaSpec(Long equipmentId, String viewerEmail) {
        EquipmentListing listing = equipmentService.findVisibleListing(equipmentId, viewerEmail);
        EquipmentCoaSpec spec = coaSpecRepository.findById(equipmentId).orElse(null);
        return toView(listing, spec);
    }

    public Map<Long, CoaSpecView> getCoaSpecsByEquipmentIds(Collection<EquipmentListing> listings) {
        if (listings == null || listings.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = listings.stream().map(EquipmentListing::getId).toList();
        Map<Long, EquipmentCoaSpec> byId = coaSpecRepository.findByEquipmentIdIn(ids).stream()
                .collect(Collectors.toMap(EquipmentCoaSpec::getEquipmentId, s -> s));
        Map<Long, CoaSpecView> result = new LinkedHashMap<>();
        for (EquipmentListing listing : listings) {
            result.put(listing.getId(), toView(listing, byId.get(listing.getId())));
        }
        return result;
    }

    @Transactional
    public CoaSpecView upsertOwnerCoaSpec(Long equipmentId, String ownerEmail, CoaSpecUpsertRequest request) {
        EquipmentListing listing = equipmentService.findOwnedListing(equipmentId, ownerEmail);
        EquipmentCoaSpec spec = coaSpecRepository.findById(equipmentId).orElseGet(() -> {
            EquipmentCoaSpec created = new EquipmentCoaSpec();
            created.setEquipmentId(equipmentId);
            return created;
        });
        spec.setControllerFamily(trimOrNull(request.controllerFamily()));
        spec.setOperatingVoltageV(request.operatingVoltageV());
        spec.setSupplyVoltageMinV(request.supplyVoltageMinV());
        spec.setSupplyVoltageMaxV(request.supplyVoltageMaxV());
        spec.setLogicLevelV(request.logicLevelV());
        spec.setCurrentDrawMa(request.currentDrawMa());
        spec.setMaxOutputCurrentMa(request.maxOutputCurrentMa());
        spec.setCommunicationInterfaces(normalizeInterfacesString(request.communicationInterfaces()));
        spec.setGpioPinsRequired(request.gpioPinsRequired());
        spec.setGpioPinsAvailable(request.gpioPinsAvailable());
        spec.setPowerSourceType(trimOrNull(request.powerSourceType()));
        spec.setMotorType(trimOrNull(request.motorType()));
        spec.setDriverMaxVoltageV(request.driverMaxVoltageV());
        spec.setDriverMaxCurrentA(request.driverMaxCurrentA());
        spec.setConnectorType(trimOrNull(request.connectorType()));
        spec.setReferencePurchasePriceInr(request.referencePurchasePriceInr());
        spec.setPurchasePriceSource(trimOrNull(request.purchasePriceSource()));
        spec.setCoaNotes(trimOrNull(request.coaNotes()));

        EquipmentCoaSpec saved = coaSpecRepository.saveAndFlush(spec);
        return toView(listing, saved);
    }

    @Transactional
    public void seedCoaSpecIfAbsent(EquipmentListing listing, CoaSpecUpsertRequest request) {
        if (listing == null || listing.getId() == null || coaSpecRepository.existsById(listing.getId())) {
            return;
        }
        EquipmentCoaSpec spec = new EquipmentCoaSpec();
        spec.setEquipmentId(listing.getId());
        spec.setControllerFamily(trimOrNull(request.controllerFamily()));
        spec.setOperatingVoltageV(request.operatingVoltageV());
        spec.setSupplyVoltageMinV(request.supplyVoltageMinV());
        spec.setSupplyVoltageMaxV(request.supplyVoltageMaxV());
        spec.setLogicLevelV(request.logicLevelV());
        spec.setCurrentDrawMa(request.currentDrawMa());
        spec.setMaxOutputCurrentMa(request.maxOutputCurrentMa());
        spec.setCommunicationInterfaces(normalizeInterfacesString(request.communicationInterfaces()));
        spec.setGpioPinsRequired(request.gpioPinsRequired());
        spec.setGpioPinsAvailable(request.gpioPinsAvailable());
        spec.setPowerSourceType(trimOrNull(request.powerSourceType()));
        spec.setMotorType(trimOrNull(request.motorType()));
        spec.setDriverMaxVoltageV(request.driverMaxVoltageV());
        spec.setDriverMaxCurrentA(request.driverMaxCurrentA());
        spec.setConnectorType(trimOrNull(request.connectorType()));
        spec.setReferencePurchasePriceInr(request.referencePurchasePriceInr());
        spec.setPurchasePriceSource(trimOrNull(request.purchasePriceSource()));
        spec.setCoaNotes(trimOrNull(request.coaNotes()));
        coaSpecRepository.save(spec);
    }

    public CoaSpecView toView(EquipmentListing listing, EquipmentCoaSpec spec) {
        Map<String, String> rawSpecs = listing.getSpecifications();

        String family = firstNonBlank(spec != null ? spec.getControllerFamily() : null,
                findRawSpec(rawSpecs, "controller_family", "architecture", "mcu"));
        BigDecimal opV = spec != null && spec.getOperatingVoltageV() != null
                ? spec.getOperatingVoltageV()
                : parseDecimal(findRawSpec(rawSpecs, "operating_voltage_v", "voltage_v", "operating_voltage"));
        BigDecimal supMinV = spec != null ? spec.getSupplyVoltageMinV() : parseDecimal(findRawSpec(rawSpecs, "supply_voltage_min_v"));
        BigDecimal supMaxV = spec != null ? spec.getSupplyVoltageMaxV() : parseDecimal(findRawSpec(rawSpecs, "supply_voltage_max_v"));
        BigDecimal logicV = spec != null && spec.getLogicLevelV() != null
                ? spec.getLogicLevelV()
                : parseDecimal(findRawSpec(rawSpecs, "logic_level_v", "logic_voltage"));
        Integer currentDraw = spec != null && spec.getCurrentDrawMa() != null
                ? spec.getCurrentDrawMa()
                : parseInteger(findRawSpec(rawSpecs, "current_draw_ma", "current_ma"));
        Integer maxOutput = spec != null && spec.getMaxOutputCurrentMa() != null
                ? spec.getMaxOutputCurrentMa()
                : parseInteger(findRawSpec(rawSpecs, "max_output_current_ma", "max_current_ma"));
        List<String> buses = parseInterfaces(firstNonBlank(
                spec != null ? spec.getCommunicationInterfaces() : null,
                findRawSpec(rawSpecs, "communication_interfaces", "interfaces", "bus_interfaces")
        ));
        Integer gpioReq = spec != null && spec.getGpioPinsRequired() != null
                ? spec.getGpioPinsRequired()
                : parseInteger(findRawSpec(rawSpecs, "gpio_pins_required"));
        Integer gpioAvail = spec != null && spec.getGpioPinsAvailable() != null
                ? spec.getGpioPinsAvailable()
                : parseInteger(findRawSpec(rawSpecs, "gpio_pins_available"));
        String powerSource = firstNonBlank(spec != null ? spec.getPowerSourceType() : null,
                findRawSpec(rawSpecs, "power_source_type"));
        String motorType = firstNonBlank(spec != null ? spec.getMotorType() : null,
                findRawSpec(rawSpecs, "motor_type"));
        BigDecimal driverMaxV = spec != null && spec.getDriverMaxVoltageV() != null
                ? spec.getDriverMaxVoltageV()
                : parseDecimal(findRawSpec(rawSpecs, "driver_max_voltage_v"));
        BigDecimal driverMaxA = spec != null && spec.getDriverMaxCurrentA() != null
                ? spec.getDriverMaxCurrentA()
                : parseDecimal(findRawSpec(rawSpecs, "driver_max_current_a"));
        String connector = firstNonBlank(spec != null ? spec.getConnectorType() : null,
                findRawSpec(rawSpecs, "connector_type", "connector"));
        BigDecimal refPrice = spec != null && spec.getReferencePurchasePriceInr() != null
                ? spec.getReferencePurchasePriceInr()
                : parseDecimal(findRawSpec(rawSpecs, "reference_purchase_price_inr", "purchase_price_inr"));
        String priceSource = firstNonBlank(spec != null ? spec.getPurchasePriceSource() : null,
                findRawSpec(rawSpecs, "purchase_price_source"));

        List<String> missing = new ArrayList<>();
        if (opV == null) missing.add("operatingVoltageV");
        if (logicV == null) missing.add("logicLevelV");
        if (buses.isEmpty()) missing.add("communicationInterfaces");

        boolean isController = family != null && (
                family.toUpperCase(Locale.ROOT).contains("ARDUINO")
                        || family.toUpperCase(Locale.ROOT).contains("ESP")
                        || family.toUpperCase(Locale.ROOT).contains("RASPBERRY")
                        || family.toUpperCase(Locale.ROOT).contains("STM")
        );
        if (isController && gpioAvail == null) {
            missing.add("gpioPinsAvailable");
        }

        return new CoaSpecView(
                listing.getId(),
                listing.getName(),
                listing.getCategory().getName(),
                spec != null,
                family,
                opV,
                supMinV,
                supMaxV,
                logicV,
                currentDraw,
                maxOutput,
                buses,
                gpioReq,
                gpioAvail,
                powerSource,
                motorType,
                driverMaxV,
                driverMaxA,
                connector,
                refPrice,
                priceSource,
                spec != null ? spec.getCoaNotes() : null,
                List.copyOf(missing),
                spec != null ? spec.getUpdatedAt() : listing.getUpdatedAt()
        );
    }

    public static List<String> parseInterfaces(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split("[,;/|\\s]+"))
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .filter(s -> !s.isBlank())
                .distinct()
                .toList();
    }

    private static String normalizeInterfacesString(String raw) {
        List<String> tokens = parseInterfaces(raw);
        return tokens.isEmpty() ? null : String.join(",", tokens);
    }

    private static String findRawSpec(Map<String, String> specs, String... keys) {
        if (specs == null || specs.isEmpty()) {
            return null;
        }
        for (String candidateKey : keys) {
            for (Map.Entry<String, String> entry : specs.entrySet()) {
                if (entry.getKey() != null && entry.getKey().trim().equalsIgnoreCase(candidateKey)) {
                    String val = trimOrNull(entry.getValue());
                    if (val != null) {
                        return val;
                    }
                }
            }
        }
        return null;
    }

    private static BigDecimal parseDecimal(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.replaceAll("[^0-9.\\-]", "");
        if (cleaned.isBlank() || "-".equals(cleaned) || ".".equals(cleaned)) {
            return null;
        }
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Integer parseInteger(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.replaceAll("[^0-9\\-]", "");
        if (cleaned.isBlank() || "-".equals(cleaned)) {
            return null;
        }
        try {
            return Integer.parseInt(cleaned);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String firstNonBlank(String primary, String secondary) {
        return Optional.ofNullable(trimOrNull(primary)).orElseGet(() -> trimOrNull(secondary));
    }

    private static String trimOrNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
