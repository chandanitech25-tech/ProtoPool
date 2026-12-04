package com.protopool.booking.service;

import com.protopool.booking.dto.BookingDtos;
import com.protopool.booking.dto.BookingDtos.AvailabilityResponse;
import com.protopool.booking.dto.BookingDtos.RentalQuoteResponse;
import com.protopool.equipment.EquipmentListing;
import com.protopool.equipment.EquipmentService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * Authoritative read-only rental price quotation service.
 * Always computes prices server-side from the equipment listing's authoritative rates.
 */
@Service
@Transactional(readOnly = true)
public class RentalQuotationService {

    private final EquipmentService equipmentService;
    private final BookingAvailabilityService availabilityService;

    public RentalQuotationService(
            EquipmentService equipmentService,
            BookingAvailabilityService availabilityService
    ) {
        this.equipmentService = equipmentService;
        this.availabilityService = availabilityService;
    }

    public RentalQuoteResponse calculateQuote(
            Long equipmentId,
            LocalDate startDate,
            LocalDate endDate,
            int quantity,
            String viewerEmail
    ) {
        AvailabilityResponse availability = availabilityService.checkAvailability(
                equipmentId, startDate, endDate, quantity, viewerEmail);
        EquipmentListing listing = equipmentService.findVisibleListing(equipmentId, viewerEmail);
        return calculateQuoteForAvailability(listing, availability);
    }

    public RentalQuoteResponse calculateQuoteForAvailability(
            EquipmentListing listing,
            AvailabilityResponse availability
    ) {
        int quantity = availability.requestedQuantity();
        BigDecimal dailyRate = listing.getDailyRate().setScale(2, RoundingMode.HALF_UP);
        BigDecimal unitDeposit = (listing.getDeposit() != null ? listing.getDeposit() : BigDecimal.ZERO)
                .setScale(2, RoundingMode.HALF_UP);

        BigDecimal multiplier = BigDecimal.valueOf(availability.rentalDays())
                .multiply(BigDecimal.valueOf(quantity));
        BigDecimal rentalSubtotal = dailyRate.multiply(multiplier).setScale(2, RoundingMode.HALF_UP);
        BigDecimal refundableDeposit = unitDeposit.multiply(BigDecimal.valueOf(quantity))
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalEstimatedAmount = rentalSubtotal.add(refundableDeposit).setScale(2, RoundingMode.HALF_UP);

        return new RentalQuoteResponse(
                listing.getId(),
                listing.getName(),
                availability.timezone(),
                availability.startDate(),
                availability.endDate(),
                availability.rentalDays(),
                quantity,
                dailyRate,
                rentalSubtotal,
                unitDeposit,
                refundableDeposit,
                totalEstimatedAmount,
                BookingDtos.CURRENCY_INR,
                availability.availableQuantity(),
                availability.fulfillable()
        );
    }
}
