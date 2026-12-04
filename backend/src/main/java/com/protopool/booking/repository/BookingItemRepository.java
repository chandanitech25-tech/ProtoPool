package com.protopool.booking.repository;

import com.protopool.booking.model.BookingItem;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface BookingItemRepository extends JpaRepository<BookingItem, Long> {

    @EntityGraph(attributePaths = {"equipment"})
    List<BookingItem> findByBookingIdOrderByIdAsc(Long bookingId);

    @EntityGraph(attributePaths = {"equipment", "booking"})
    List<BookingItem> findByBookingIdInOrderByBookingIdAscIdAsc(Collection<Long> bookingIds);
}
