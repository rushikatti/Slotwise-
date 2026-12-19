package com.slotwise;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;


import java.time.Duration;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * Throwaway Postgres, Redis and RabbitMQ for the integration tests.
 *
 * The containers are static and started once for the whole test run ("singleton container"
 * pattern), so every Spring context that imports this class shares them instead of
 * starting its own. @ServiceConnection tells Spring Boot to point the datasource, Redis
 * and RabbitMQ settings at these containers, overriding application.properties.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    // Testcontainers has no official Redis module, so a plain container is used
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3-management")
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1)
                    .withStartupTimeout(Duration.ofMinutes(3)));

    static {
        // start all three in parallel; the Ryuk cleanup container removes them when the JVM exits
        Startables.deepStart(POSTGRES, REDIS, RABBIT).join();
    }

    // destroyMethod = "" : Spring must not stop a container that other contexts still use
    @Bean(destroyMethod = "")
    @ServiceConnection
    JdbcDatabaseContainer<?> postgresContainer() {
        return POSTGRES;
    }

    @Bean(destroyMethod = "")
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
        return REDIS;
    }

    @Bean(destroyMethod = "")
    @ServiceConnection
    RabbitMQContainer rabbitContainer() {
        return RABBIT;
    }
}