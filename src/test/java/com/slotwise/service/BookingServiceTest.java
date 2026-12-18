package com.slotwise.service;

import com.slotwise.dto.BookingResponse;
import com.slotwise.entity.Booking;
import com.slotwise.entity.BookingStatus;
import com.slotwise.entity.Resource;
import com.slotwise.entity.Slot;
import com.slotwise.entity.SlotStatus;
import com.slotwise.entity.User;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long TENANT_ID = 1L;
    private static final Long SLOT_ID = 10L;
    private static final Long RESOURCE_ID = 5L;
    private static final Long BOOKING_ID = 100L;

    @Mock private BookingRepository bookingRepository;
    @Mock private SlotRepository slotRepository;
    @Mock private UserRepository userRepository;
    @Mock private WaitlistRepository waitlistRepository;
    @Mock private SlotCacheService slotCache;
    @Mock private BookingEventPublisher bookingEvents;

    @InjectMocks
    private BookingService bookingService;

    private LocalDateTime futureStart;
    private Resource resource;

    @BeforeEach
    void setUp() {
        futureStart = LocalDateTime.now().plusDays(2).withHour(10).withMinute(0).withSecond(0).withNano(0);
        resource = new Resource();
        resource.setId(RESOURCE_ID);
        resource.setName("Dr. Sharma");
    }

    // ---------- helpers ----------

    private Slot slot(SlotStatus status, LocalDateTime start) {
        Slot s = new Slot();
        s.setId(SLOT_ID);
        s.setResource(resource);
        s.setStartTime(start);
        s.setEndTime(start.plusMinutes(30));
        s.setStatus(status);
        return s;
    }

    private User user(Long id) {
        User u = new User();
        u.setId(id);
        return u;
    }

    private Booking confirmedBooking(Slot slot) {
        Booking b = new Booking();
        b.setId(BOOKING_ID);
        b.setSlot(slot);
        b.setUser(user(USER_ID));
        b.setStatus(BookingStatus.CONFIRMED);
        return b;
    }

    private String expectedCacheKey() {
        return SlotCacheService.key(TENANT_ID, RESOURCE_ID, futureStart.toLocalDate());
    }

    // ---------- create ----------

    @Test
    void create_availableSlot_bookingConfirmed_slotBooked_cacheEvicted_eventPublished() {
        Slot slot = slot(SlotStatus.AVAILABLE, futureStart);
        when(slotRepository.findByIdAndResourceTenantId(SLOT_ID, TENANT_ID)).thenReturn(Optional.of(slot));
        when(userRepository.getReferenceById(USER_ID)).thenReturn(user(USER_ID));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(inv -> {
            Booking b = inv.getArgument(0);
            b.setId(BOOKING_ID);
            return b;
        });

        BookingResponse response = bookingService.create(USER_ID, TENANT_ID, SLOT_ID);

        assertThat(response.id()).isEqualTo(BOOKING_ID);
        assertThat(response.status()).isEqualTo("CONFIRMED");
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BOOKED);

        verify(slotRepository).saveAndFlush(slot);
        verify(slotCache).evictAfterCommit(List.of(expectedCacheKey()));

        ArgumentCaptor<BookingConfirmedEvent> eventCaptor = ArgumentCaptor.forClass(BookingConfirmedEvent.class);
        verify(bookingEvents).publishAfterCommit(eventCaptor.capture());
        BookingConfirmedEvent event = eventCaptor.getValue();
        assertThat(event.bookingId()).isEqualTo(BOOKING_ID);
        assertThat(event.userId()).isEqualTo(USER_ID);
        assertThat(event.tenantId()).isEqualTo(TENANT_ID);
        assertThat(event.resourceName()).isEqualTo("Dr. Sharma");
    }

    @Test
    void create_slotNotInCallersTenant_throwsNotFound_andSavesNothing() {
        when(slotRepository.findByIdAndResourceTenantId(SLOT_ID, TENANT_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> bookingService.create(USER_ID, TENANT_ID, SLOT_ID))
                .isInstanceOf(ResourceNotFoundException.class);

        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(bookingEvents, slotCache);
    }

    @Test
    void create_slotInThePast_throwsBadRequest_andChangesNothing() {
        Slot past = slot(SlotStatus.AVAILABLE, LocalDateTime.now().minusHours(1));
        when(slotRepository.findByIdAndResourceTenantId(SLOT_ID, TENANT_ID)).thenReturn(Optional.of(past));

        assertThatThrownBy(() -> bookingService.create(USER_ID, TENANT_ID, SLOT_ID))
                .isInstanceOf(BadRequestException.class);

        assertThat(past.getStatus()).isEqualTo(SlotStatus.AVAILABLE);
        verify(slotRepository, never()).saveAndFlush(any());
        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(bookingEvents, slotCache);
    }

    @ParameterizedTest
    @EnumSource(value = SlotStatus.class, names = "AVAILABLE", mode = EnumSource.Mode.EXCLUDE)
    void create_slotNotAvailable_throwsConflict_andChangesNothing(SlotStatus status) {
        Slot taken = slot(status, futureStart);
        when(slotRepository.findByIdAndResourceTenantId(SLOT_ID, TENANT_ID)).thenReturn(Optional.of(taken));

        assertThatThrownBy(() -> bookingService.create(USER_ID, TENANT_ID, SLOT_ID))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Slot is not available");

        verify(slotRepository, never()).saveAndFlush(any());
        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(bookingEvents, slotCache);
    }

    // The concurrency edge case: two users read the slot as AVAILABLE at the same time.
    // The loser's saveAndFlush fails because Slot.@Version no longer matches.
    @Test
    void create_lostRaceOnSlotVersion_exceptionPropagates_noBookingNoEventNoEviction() {
        Slot slot = slot(SlotStatus.AVAILABLE, futureStart);
        when(slotRepository.findByIdAndResourceTenantId(SLOT_ID, TENANT_ID)).thenReturn(Optional.of(slot));
        when(slotRepository.saveAndFlush(slot))
                .thenThrow(new OptimisticLockingFailureException("slot version changed"));

        assertThatThrownBy(() -> bookingService.create(USER_ID, TENANT_ID, SLOT_ID))
                .isInstanceOf(OptimisticLockingFailureException.class);

        verify(bookingRepository, never()).save(any());
        verifyNoInteractions(bookingEvents, slotCache);
    }

    // Last line of defence: the partial unique index on bookings(slot_id) WHERE status='CONFIRMED'.
    @Test
    void create_databaseRejectsDuplicateBooking_exceptionPropagates_noEvent() {
        Slot slot = slot(SlotStatus.AVAILABLE, futureStart);
        when(slotRepository.findByIdAndResourceTenantId(SLOT_ID, TENANT_ID)).thenReturn(Optional.of(slot));
        when(userRepository.getReferenceById(USER_ID)).thenReturn(user(USER_ID));
        when(bookingRepository.save(any(Booking.class)))
                .thenThrow(new DataIntegrityViolationException("uq_bookings_confirmed_slot"));

        assertThatThrownBy(() -> bookingService.create(USER_ID, TENANT_ID, SLOT_ID))
                .isInstanceOf(DataIntegrityViolationException.class);

        verifyNoInteractions(bookingEvents, slotCache);
    }

    // ---------- listMine ----------

    @Test
    void listMine_negativePageAndZeroSize_areClamped() {
        when(bookingRepository.findByUserId(eq(USER_ID), any(Pageable.class))).thenReturn(Page.empty());

        bookingService.listMine(USER_ID, -5, 0);

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(bookingRepository).findByUserId(eq(USER_ID), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(0);
        assertThat(captor.getValue().getPageSize()).isEqualTo(1);
    }

    @Test
    void listMine_hugeSize_isCappedAt100() {
        when(bookingRepository.findByUserId(eq(USER_ID), any(Pageable.class))).thenReturn(Page.empty());

        bookingService.listMine(USER_ID, 2, 1000);

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(bookingRepository).findByUserId(eq(USER_ID), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isEqualTo(2);
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
    }

    // ---------- cancel ----------

    @Test
    void cancel_nobodyWaiting_bookingCancelled_slotAvailableAgain_cacheEvicted_noEvent() {
        Slot slot = slot(SlotStatus.BOOKED, futureStart);
        Booking booking = confirmedBooking(slot);
        when(bookingRepository.findByIdAndUserId(BOOKING_ID, USER_ID)).thenReturn(Optional.of(booking));
        when(slotRepository.findByIdForUpdate(SLOT_ID)).thenReturn(Optional.of(slot));
        when(waitlistRepository.findFirstBySlotIdAndStatusOrderByIdAsc(SLOT_ID, WaitlistStatus.WAITING))
                .thenReturn(Optional.empty());

        BookingResponse response = bookingService.cancel(BOOKING_ID, USER_ID, TENANT_ID);

        assertThat(response.status()).isEqualTo("CANCELLED");
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.AVAILABLE);
        verify(bookingRepository).saveAndFlush(booking);
        verify(slotRepository).saveAndFlush(slot);
        verify(slotCache).evictAfterCommit(List.of(expectedCacheKey()));
        verifyNoInteractions(bookingEvents);
    }

    @Test
    void cancel_someoneWaiting_firstWaiterIsPromoted_slotStaysBooked_eventPublished() {
        Slot slot = slot(SlotStatus.BOOKED, futureStart);
        Booking booking = confirmedBooking(slot);

        WaitlistEntry waiter = new WaitlistEntry();
        waiter.setId(55L);
        waiter.setSlot(slot);
        waiter.setUser(user(8L));
        waiter.setStatus(WaitlistStatus.WAITING);

        when(bookingRepository.findByIdAndUserId(BOOKING_ID, USER_ID)).thenReturn(Optional.of(booking));
        when(slotRepository.findByIdForUpdate(SLOT_ID)).thenReturn(Optional.of(slot));
        when(waitlistRepository.findFirstBySlotIdAndStatusOrderByIdAsc(SLOT_ID, WaitlistStatus.WAITING))
                .thenReturn(Optional.of(waiter));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(inv -> {
            Booking b = inv.getArgument(0);
            b.setId(200L);
            return b;
        });

        bookingService.cancel(BOOKING_ID, USER_ID, TENANT_ID);

        // the cancelled booking is flushed BEFORE the promoted booking is inserted
        // (otherwise the one-CONFIRMED-per-slot unique index would fire)
        InOrder order = inOrder(bookingRepository);
        order.verify(bookingRepository).saveAndFlush(booking);
        ArgumentCaptor<Booking> promotedCaptor = ArgumentCaptor.forClass(Booking.class);
        order.verify(bookingRepository).save(promotedCaptor.capture());

        Booking promoted = promotedCaptor.getValue();
        assertThat(promoted.getUser().getId()).isEqualTo(8L);
        assertThat(promoted.getSlot()).isSameAs(slot);
        assertThat(promoted.getStatus()).isEqualTo(BookingStatus.CONFIRMED);

        assertThat(waiter.getStatus()).isEqualTo(WaitlistStatus.PROMOTED);
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        // the slot goes straight to the next person, so it never becomes AVAILABLE
        assertThat(slot.getStatus()).isEqualTo(SlotStatus.BOOKED);
        verify(slotRepository, never()).saveAndFlush(any());

        ArgumentCaptor<BookingConfirmedEvent> eventCaptor = ArgumentCaptor.forClass(BookingConfirmedEvent.class);
        verify(bookingEvents).publishAfterCommit(eventCaptor.capture());
        assertThat(eventCaptor.getValue().userId()).isEqualTo(8L);
        assertThat(eventCaptor.getValue().bookingId()).isEqualTo(200L);

        verify(slotCache).evictAfterCommit(List.of(expectedCacheKey()));
    }

    @Test
    void cancel_bookingBelongsToSomeoneElse_throwsNotFound_andLocksNothing() {
        when(bookingRepository.findByIdAndUserId(BOOKING_ID, USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> bookingService.cancel(BOOKING_ID, USER_ID, TENANT_ID))
                .isInstanceOf(ResourceNotFoundException.class);

        verifyNoInteractions(slotRepository, waitlistRepository, bookingEvents, slotCache);
    }

    @Test
    void cancel_alreadyCancelled_throwsConflict_andLocksNothing() {
        Slot slot = slot(SlotStatus.AVAILABLE, futureStart);
        Booking booking = confirmedBooking(slot);
        booking.setStatus(BookingStatus.CANCELLED);
        when(bookingRepository.findByIdAndUserId(BOOKING_ID, USER_ID)).thenReturn(Optional.of(booking));

        assertThatThrownBy(() -> bookingService.cancel(BOOKING_ID, USER_ID, TENANT_ID))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Booking is already cancelled");

        verifyNoInteractions(slotRepository, waitlistRepository, bookingEvents, slotCache);
    }
}