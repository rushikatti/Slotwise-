package com.slotwise.dto;

import com.slotwise.entity.Slot;
import com.slotwise.entity.WaitlistEntry;

import java.time.LocalDateTime;

public record WaitlistResponse(
        Long id,
        Long slotId,
        Long resourceId,
        String resourceName,
        LocalDateTime startTime,
        String status,
        long position,
        LocalDateTime createdAt) {

    public static WaitlistResponse from(WaitlistEntry e, long position) {
        Slot slot = e.getSlot();
        return new WaitlistResponse(
                e.getId(),
                slot.getId(),
                slot.getResource().getId(),
                slot.getResource().getName(),
                slot.getStartTime(),
                e.getStatus().name(),
                position,
                e.getCreatedAt());
    }
}
