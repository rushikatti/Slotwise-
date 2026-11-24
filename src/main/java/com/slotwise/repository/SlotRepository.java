package com.slotwise.repository;

import com.slotwise.entity.Slot;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface SlotRepository extends JpaRepository<Slot, Long> {

    // all slots of one resource that start inside [from, to)
    @Query("select s from Slot s where s.resource.id = :resourceId "
            + "and s.startTime >= :from and s.startTime < :to order by s.startTime")
    List<Slot> findInRange(@Param("resourceId") Long resourceId,
                           @Param("from") LocalDateTime from,
                           @Param("to") LocalDateTime to);

    // find a slot only if its resource belongs to this tenant (otherwise empty -> 404)
    Optional<Slot> findByIdAndResourceTenantId(Long id, Long tenantId);

    // SELECT ... FOR UPDATE: cancelling a booking and joining/leaving the waitlist
    // take this lock so they can never interleave on the same slot
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Slot s where s.id = :id")
    Optional<Slot> findByIdForUpdate(@Param("id") Long id);
}
