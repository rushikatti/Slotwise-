package com.slotwise.messaging;

import org.springframework.amqp.core.Queue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitConfig {

    public static final String BOOKING_QUEUE = "booking.confirmations";

    // durable = the queue survives a RabbitMQ restart
    @Bean
    public Queue bookingQueue() {
        return new Queue(BOOKING_QUEUE, true);
    }
}