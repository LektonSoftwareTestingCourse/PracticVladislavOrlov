package com.processing.transactionlogger.listener;

import com.processing.common.dto.transactionlogger.TransactionRequest;
import com.processing.common.dto.transactionlogger.TransactionStatus;
import com.processing.transactionlogger.config.DlqTopologyConfig;
import com.processing.transactionlogger.config.RabbitMQConfig;
import com.processing.transactionlogger.repository.TransactionRepository;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.concurrent.TimeUnit;

/**
 * Интеграционный тест poison message → DLQ (практика 6, задание 4).
 * <p>
 * Публикует в exchange {@code smp.transactions} сообщение с битым JSON и проверяет,
 * что оно уходит в dead-letter очередь {@code transaction-log-dlq}, не блокируя
 * основную очередь {@code transaction-log}, и что сервис продолжает обрабатывать
 * следующие валидные сообщения.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate"
})
@Import(DlqTopologyConfig.class)
class TransactionLoggerPoisonMessageIT {

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitMq = new RabbitMQContainer("rabbitmq:3.13-management");

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private TransactionRepository transactionRepository;

    @BeforeEach
    void cleanUp() {
        amqpAdmin.purgeQueue(RabbitMQConfig.QUEUE);
        amqpAdmin.purgeQueue(RabbitMQConfig.DLQ_QUEUE);
        transactionRepository.deleteAllInBatch();
    }

    @Test
    void poisonMessageIsDeadLetteredAndMainQueueStaysEmpty() {
        rabbitTemplate.convertAndSend(
            RabbitMQConfig.EXCHANGE,
            RabbitMQConfig.ROUTING_KEY,
            "{\"this\": \"is not a valid transaction json\"}"
        );

        // Проверка содержимого DLQ должна быть быстрой: у DLQ TTL 60 секунд,
        // сообщения в ней протухают, иначе тест станет флаки по внешней причине.
        await().atMost(5, TimeUnit.SECONDS)
            .pollInterval(100, TimeUnit.MILLISECONDS)
            .untilAsserted(() ->
                assertThat(messageCount(RabbitMQConfig.DLQ_QUEUE)).isEqualTo(1));

        assertThat(messageCount(RabbitMQConfig.QUEUE)).isZero();
    }

    @Test
    void validMessageIsStillProcessedAfterPoisonMessage() {
        rabbitTemplate.convertAndSend(
            RabbitMQConfig.EXCHANGE,
            RabbitMQConfig.ROUTING_KEY,
            "broken-json-payload"
        );
        await().atMost(5, TimeUnit.SECONDS)
            .pollInterval(100, TimeUnit.MILLISECONDS)
            .untilAsserted(() ->
                assertThat(messageCount(RabbitMQConfig.DLQ_QUEUE)).isEqualTo(1));

        TransactionRequest valid = validTransaction();
        rabbitTemplate.convertAndSend(RabbitMQConfig.EXCHANGE, RabbitMQConfig.ROUTING_KEY, valid);

        await().atMost(5, TimeUnit.SECONDS)
            .pollInterval(100, TimeUnit.MILLISECONDS)
            .untilAsserted(() ->
                assertThat(transactionRepository.findById(valid.id())).isPresent());

        assertThat(messageCount(RabbitMQConfig.QUEUE)).isZero();
    }

    private Integer messageCount(String queue) {
        QueueInformation info = amqpAdmin.getQueueInfo(queue);
        return info == null ? null : info.getMessageCount();
    }

    private static TransactionRequest validTransaction() {
        Instant now = Instant.now();
        return new TransactionRequest(
            UUID.randomUUID(),
            "0110",
            "123456",
            "012345678901",
            "4000000000000001",
            "000000",
            new BigDecimal("15000"),
            "643",
            "TERM0001",
            "POS",
            "MERCH0000000001",
            "5045",
            "ACQ001",
            "ISS001",
            new BigDecimal("0"),
            TransactionStatus.APPROVED,
            null,
            "AUTH00",
            42,
            now,
            now
        );
    }
}
