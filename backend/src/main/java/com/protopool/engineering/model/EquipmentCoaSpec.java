package com.protopool.engineering.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Optional Computer Organization & Architecture (COA) and electrical metadata
 * associated 1:1 with an {@code equipment_listings} record.
 * Never fabricates unknown ratings; nullable columns remain NULL until explicitly supplied.
 */
@Entity
@Table(name = "equipment_coa_specs")
public class EquipmentCoaSpec {

    @Id
    @Column(name = "equipment_id")
    private Long equipmentId;

    @Column(name = "controller_family", length = 64)
    private String controllerFamily;

    @Column(name = "operating_voltage_v", precision = 5, scale = 2)
    private BigDecimal operatingVoltageV;

    @Column(name = "supply_voltage_min_v", precision = 5, scale = 2)
    private BigDecimal supplyVoltageMinV;

    @Column(name = "supply_voltage_max_v", precision = 5, scale = 2)
    private BigDecimal supplyVoltageMaxV;

    @Column(name = "logic_level_v", precision = 4, scale = 2)
    private BigDecimal logicLevelV;

    @Column(name = "current_draw_ma")
    private Integer currentDrawMa;

    @Column(name = "max_output_current_ma")
    private Integer maxOutputCurrentMa;

    @Column(name = "communication_interfaces", length = 200)
    private String communicationInterfaces;

    @Column(name = "gpio_pins_required")
    private Integer gpioPinsRequired;

    @Column(name = "gpio_pins_available")
    private Integer gpioPinsAvailable;

    @Column(name = "power_source_type", length = 48)
    private String powerSourceType;

    @Column(name = "motor_type", length = 48)
    private String motorType;

    @Column(name = "driver_max_voltage_v", precision = 5, scale = 2)
    private BigDecimal driverMaxVoltageV;

    @Column(name = "driver_max_current_a", precision = 6, scale = 2)
    private BigDecimal driverMaxCurrentA;

    @Column(name = "connector_type", length = 80)
    private String connectorType;

    @Column(name = "reference_purchase_price_inr", precision = 12, scale = 2)
    private BigDecimal referencePurchasePriceInr;

    @Column(name = "purchase_price_source", length = 160)
    private String purchasePriceSource;

    @Column(name = "coa_notes", length = 500)
    private String coaNotes;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        this.updatedAt = Instant.now();
    }

    public Long getEquipmentId() { return equipmentId; }
    public void setEquipmentId(Long equipmentId) { this.equipmentId = equipmentId; }
    public String getControllerFamily() { return controllerFamily; }
    public void setControllerFamily(String controllerFamily) { this.controllerFamily = controllerFamily; }
    public BigDecimal getOperatingVoltageV() { return operatingVoltageV; }
    public void setOperatingVoltageV(BigDecimal operatingVoltageV) { this.operatingVoltageV = operatingVoltageV; }
    public BigDecimal getSupplyVoltageMinV() { return supplyVoltageMinV; }
    public void setSupplyVoltageMinV(BigDecimal supplyVoltageMinV) { this.supplyVoltageMinV = supplyVoltageMinV; }
    public BigDecimal getSupplyVoltageMaxV() { return supplyVoltageMaxV; }
    public void setSupplyVoltageMaxV(BigDecimal supplyVoltageMaxV) { this.supplyVoltageMaxV = supplyVoltageMaxV; }
    public BigDecimal getLogicLevelV() { return logicLevelV; }
    public void setLogicLevelV(BigDecimal logicLevelV) { this.logicLevelV = logicLevelV; }
    public Integer getCurrentDrawMa() { return currentDrawMa; }
    public void setCurrentDrawMa(Integer currentDrawMa) { this.currentDrawMa = currentDrawMa; }
    public Integer getMaxOutputCurrentMa() { return maxOutputCurrentMa; }
    public void setMaxOutputCurrentMa(Integer maxOutputCurrentMa) { this.maxOutputCurrentMa = maxOutputCurrentMa; }
    public String getCommunicationInterfaces() { return communicationInterfaces; }
    public void setCommunicationInterfaces(String communicationInterfaces) { this.communicationInterfaces = communicationInterfaces; }
    public Integer getGpioPinsRequired() { return gpioPinsRequired; }
    public void setGpioPinsRequired(Integer gpioPinsRequired) { this.gpioPinsRequired = gpioPinsRequired; }
    public Integer getGpioPinsAvailable() { return gpioPinsAvailable; }
    public void setGpioPinsAvailable(Integer gpioPinsAvailable) { this.gpioPinsAvailable = gpioPinsAvailable; }
    public String getPowerSourceType() { return powerSourceType; }
    public void setPowerSourceType(String powerSourceType) { this.powerSourceType = powerSourceType; }
    public String getMotorType() { return motorType; }
    public void setMotorType(String motorType) { this.motorType = motorType; }
    public BigDecimal getDriverMaxVoltageV() { return driverMaxVoltageV; }
    public void setDriverMaxVoltageV(BigDecimal driverMaxVoltageV) { this.driverMaxVoltageV = driverMaxVoltageV; }
    public BigDecimal getDriverMaxCurrentA() { return driverMaxCurrentA; }
    public void setDriverMaxCurrentA(BigDecimal driverMaxCurrentA) { this.driverMaxCurrentA = driverMaxCurrentA; }
    public String getConnectorType() { return connectorType; }
    public void setConnectorType(String connectorType) { this.connectorType = connectorType; }
    public BigDecimal getReferencePurchasePriceInr() { return referencePurchasePriceInr; }
    public void setReferencePurchasePriceInr(BigDecimal referencePurchasePriceInr) { this.referencePurchasePriceInr = referencePurchasePriceInr; }
    public String getPurchasePriceSource() { return purchasePriceSource; }
    public void setPurchasePriceSource(String purchasePriceSource) { this.purchasePriceSource = purchasePriceSource; }
    public String getCoaNotes() { return coaNotes; }
    public void setCoaNotes(String coaNotes) { this.coaNotes = coaNotes; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
