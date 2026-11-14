package com.slotwise.messaging;

import java.time.LocalDateTime;

public record BookingConfirmedEvent(
        Long bookingId,
        Long userId,
        Long tenantId,
        String resourceName,
        LocalDateTime startTime) {
}