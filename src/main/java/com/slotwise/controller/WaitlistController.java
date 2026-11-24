package com.slotwise.controller;

import com.slotwise.config.AuthenticatedUser;
import com.slotwise.dto.ApiResponse;
import com.slotwise.dto.BookingRequest;
import com.slotwise.dto.PagedResponse;
import com.slotwise.dto.WaitlistResponse;
import com.slotwise.ratelimit.RateLimiterService;
import com.slotwise.service.WaitlistService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/waitlist")
@RequiredArgsConstructor
public class WaitlistController {

    private final WaitlistService waitlistService;
    private final RateLimiterService rateLimiter;

    @PostMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<ApiResponse<WaitlistResponse>> join(
            @Valid @RequestBody BookingRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        rateLimiter.checkBooking(user.userId());
        WaitlistResponse response = waitlistService.join(user.userId(), user.tenantId(), request.slotId());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }

    @GetMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<ApiResponse<PagedResponse<WaitlistResponse>>> listMine(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return ResponseEntity.ok(ApiResponse.success(waitlistService.listMine(user.userId(), page, size)));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<ApiResponse<WaitlistResponse>> leave(
            @PathVariable Long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return ResponseEntity.ok(ApiResponse.success(waitlistService.leave(id, user.userId())));
    }
}
