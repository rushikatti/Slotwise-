package com.slotwise.repository;

import com.slotwise.entity.WaitlistEntry;
import com.slotwise.entity.WaitlistStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface WaitlistRepository extends JpaRepository<WaitlistEntry, Long> {

    // the person who has waited longest for this slot
    Optional<WaitlistEntry> findFirstBySlotIdAndStatusOrderByIdAsc(Long slotId, WaitlistStatus status);

    boolean existsBySlotIdAndUserIdAndStatus(Long slotId, Long userId, WaitlistStatus status);

    // 1-based place in the queue
    long countBySlotIdAndStatusAndIdLessThanEqual(Long slotId, WaitlistStatus status, Long id);

    Page<WaitlistEntry> findByUserId(Long userId, Pageable pageable);

    Optional<WaitlistEntry> findByIdAndUserId(Long id, Long userId);

    @Query("select count(b) > 0 from Booking b where b.slot.id = :slotId and b.user.id = :userId "
            + "and b.status = com.slotwise.entity.BookingStatus.CONFIRMED")
    boolean userHoldsSlot(@Param("slotId") Long slotId, @Param("userId") Long userId);
}
