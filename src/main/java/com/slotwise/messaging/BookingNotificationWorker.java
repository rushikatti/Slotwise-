package com.slotwise.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

// only exists when the app is started with the "worker" profile
@Slf4j
@Component
@Profile("worker")
@RequiredArgsConstructor
public class BookingNotificationWorker {

    private final JsonMapper jsonMapper;

    @RabbitListener(queues = RabbitConfig.BOOKING_QUEUE)
    public void handle(String json) {
        BookingConfirmedEvent event = jsonMapper.readValue(json, BookingConfirmedEvent.class);
        // mock "email": the pattern matters here, not the delivery
        log.info("MOCK EMAIL -> user {} : booking #{} confirmed for {} at {}",
                event.userId(), event.bookingId(), event.resourceName(), event.startTime());
    }
}