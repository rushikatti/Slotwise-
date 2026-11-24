package com.slotwise.service;

import com.slotwise.dto.BookingResponse;
import com.slotwise.dto.PagedResponse;
import com.slotwise.entity.Booking;
import com.slotwise.entity.BookingStatus;
import com.slotwise.entity.Slot;
import com.slotwise.entity.SlotStatus;
import com.slotwise.entity.WaitlistEntry;
import com.slotwise.entity.WaitlistStatus;
import com.slotwise.exception.BadRequestException;
import com.slotwise.exception.ConflictException;
import com.slotwise.exception.ResourceNotFoundException;
import com.slotwise.messaging.BookingConfirmedEvent;
import com.slotwise.messaging.BookingEventPublisher;
import com.slotwise.repository.BookingRepository;
import com.slotwise.repository.SlotRepository;
import com.slotwise.repository.UserRepository;
import com.slotwise.repository.WaitlistRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class BookingService {

    private final BookingRepository bookingRepository;
    private final SlotRepository slotRepository;
    private final UserRepository userRepository;
    private final WaitlistRepository waitlistRepository;
    private final SlotCacheService slotCache;
    private final BookingEventPublisher bookingEvents;

    @Transactional
    public BookingResponse create(Long userId, Long tenantId, Long slotId) {
        // slot must belong to the caller's tenant, otherwise it looks like it doesn't exist
        Slot slot = slotRepository.findByIdAndResourceTenantId(slotId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Slot not found"));

        if (slot.getStartTime().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("Cannot book a slot in the past");
        }
        if (slot.getStatus() != SlotStatus.AVAILABLE) {
            throw new ConflictException("Slot is not available");
        }

        slot.setStatus(SlotStatus.BOOKED);
        slotRepository.saveAndFlush(slot);   // @Version on Slot is checked here

        Booking booking = new Booking();
        booking.setSlot(slot);
        booking.setUser(userRepository.getReferenceById(userId));
        booking.setStatus(BookingStatus.CONFIRMED);
        Booking saved = bookingRepository.save(booking);

        // the cached list for this slot's day is now wrong: drop it once the commit succeeds
        slotCache.evictAfterCommit(List.of(SlotCacheService.key(
                tenantId, slot.getResource().getId(), slot.getStartTime().toLocalDate())));

        bookingEvents.publishAfterCommit(new BookingConfirmedEvent(
                saved.getId(), userId, tenantId,
                slot.getResource().getName(), slot.getStartTime()));

        return BookingResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public PagedResponse<BookingResponse> listMine(Long userId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        var pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "id"));
        return PagedResponse.from(
                bookingRepository.findByUserId(userId, pageable).map(BookingResponse::from));
    }

    @Transactional
    public BookingResponse cancel(Long bookingId, Long userId, Long tenantId) {
        Booking booking = bookingRepository.findByIdAndUserId(bookingId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found"));

        if (booking.getStatus() == BookingStatus.CANCELLED) {
            throw new ConflictException("Booking is already cancelled");
        }

        // lock the slot row: a waitlist join/leave cannot slip in between
        // "is anyone waiting?" and "free the slot"
        Slot slot = slotRepository.findByIdForUpdate(booking.getSlot().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Slot not found"));

        booking.setStatus(BookingStatus.CANCELLED);
        bookingRepository.saveAndFlush(booking);   // leaves CONFIRMED before any new booking is inserted

        Optional<WaitlistEntry> next = waitlistRepository
                .findFirstBySlotIdAndStatusOrderByIdAsc(slot.getId(), WaitlistStatus.WAITING);

        if (next.isPresent()) {
            // hand the slot straight to the person who has waited longest; it stays BOOKED
            WaitlistEntry entry = next.get();
            entry.setStatus(WaitlistStatus.PROMOTED);

            Booking promoted = new Booking();
            promoted.setSlot(slot);
            promoted.setUser(entry.getUser());
            promoted.setStatus(BookingStatus.CONFIRMED);
            promoted = bookingRepository.save(promoted);

            bookingEvents.publishAfterCommit(new BookingConfirmedEvent(
                    promoted.getId(), entry.getUser().getId(), tenantId,
                    slot.getResource().getName(), slot.getStartTime()));
        } else {
            slot.setStatus(SlotStatus.AVAILABLE);   // nobody waiting: frees the slot again
            slotRepository.saveAndFlush(slot);
        }

        slotCache.evictAfterCommit(List.of(SlotCacheService.key(
                tenantId, slot.getResource().getId(), slot.getStartTime().toLocalDate())));

        return BookingResponse.from(booking);
    }
}
