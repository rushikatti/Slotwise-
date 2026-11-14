package com.slotwise.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Service
@RequiredArgsConstructor
public class BookingEventPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final JsonMapper jsonMapper;

    // sends the message only after the surrounding transaction commits
    public void publishAfterCommit(BookingConfirmedEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(event);
                }
            });
        } else {
            send(event);
        }
    }

    private void send(BookingConfirmedEvent event) {
        try {
            String json = jsonMapper.writeValueAsString(event);
            // default exchange ("") routes by queue name
            rabbitTemplate.convertAndSend("", RabbitConfig.BOOKING_QUEUE, json);
        } catch (RuntimeException e) {
            // the booking is already committed; a lost notification must not fail the request
            log.error("Could not publish booking event for booking {}: {}", event.bookingId(), e.toString());
        }
    }
}