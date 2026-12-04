package com.protopool.booking.repository;

import com.protopool.booking.model.BookingReturnInspection;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BookingReturnInspectionRepository extends JpaRepository<BookingReturnInspection, Long> {

    @EntityGraph(attributePaths = {"inspectedBy", "maintenanceRecord"})
    Optional<BookingReturnInspection> findByBookingId(Long bookingId);

    boolean existsByBookingId(Long bookingId);
}
