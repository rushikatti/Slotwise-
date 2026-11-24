package com.slotwise.service;

import com.slotwise.dto.PagedResponse;
import com.slotwise.dto.WaitlistResponse;
import com.slotwise.entity.Slot;
import com.slotwise.entity.SlotStatus;
import com.slotwise.entity.WaitlistEntry;
import com.slotwise.entity.WaitlistStatus;
import com.slotwise.exception.BadRequestException;
import com.slotwise.exception.ConflictException;
import com.slotwise.exception.ResourceNotFoundException;
import com.slotwise.repository.SlotRepository;
import com.slotwise.repository.UserRepository;
import com.slotwise.repository.WaitlistRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class WaitlistService {

    private final WaitlistRepository waitlistRepository;
    private final SlotRepository slotRepository;
    private final UserRepository userRepository;
    private final EntityManager entityManager;

    @Transactional
    public WaitlistResponse join(Long userId, Long tenantId, Long slotId) {
        // lock first, then read: the status we check below cannot change under us
        Slot slot = slotRepository.findByIdForUpdate(slotId)
                .filter(s -> s.getResource().getTenant().getId().equals(tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("Slot not found"));

        if (slot.getStartTime().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("Cannot join the waitlist for a slot in the past");
        }
        if (slot.getStatus() != SlotStatus.BOOKED) {
            throw new ConflictException("Slot is available, book it directly");
        }
        if (waitlistRepository.userHoldsSlot(slotId, userId)) {
            throw new ConflictException("You already hold this slot");
        }
        if (waitlistRepository.existsBySlotIdAndUserIdAndStatus(slotId, userId, WaitlistStatus.WAITING)) {
            throw new ConflictException("You are already on the waitlist for this slot");
        }

        WaitlistEntry entry = new WaitlistEntry();
        entry.setSlot(slot);
        entry.setUser(userRepository.getReferenceById(userId));
        entry.setStatus(WaitlistStatus.WAITING);
        entry.setCreatedAt(LocalDateTime.now());
        entry = waitlistRepository.save(entry);

        return WaitlistResponse.from(entry, position(entry));
    }

    @Transactional(readOnly = true)
    public PagedResponse<WaitlistResponse> listMine(Long userId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        var pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "id"));
        return PagedResponse.from(
                waitlistRepository.findByUserId(userId, pageable)
                        .map(e -> WaitlistResponse.from(e, position(e))));
    }

    @Transactional
    public WaitlistResponse leave(Long entryId, Long userId) {
        WaitlistEntry entry = waitlistRepository.findByIdAndUserId(entryId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Waitlist entry not found"));

        // same lock a cancellation takes, so we cannot race with being promoted
        slotRepository.findByIdForUpdate(entry.getSlot().getId());
        entityManager.refresh(entry);   // re-read the status now that we hold the lock

        if (entry.getStatus() != WaitlistStatus.WAITING) {
            throw new ConflictException("You are no longer waiting for this slot");
        }
        entry.setStatus(WaitlistStatus.CANCELLED);
        return WaitlistResponse.from(entry, 0);
    }

    private long position(WaitlistEntry e) {
        if (e.getStatus() != WaitlistStatus.WAITING) {
            return 0;
        }
        return waitlistRepository.countBySlotIdAndStatusAndIdLessThanEqual(
                e.getSlot().getId(), WaitlistStatus.WAITING, e.getId());
    }
}
