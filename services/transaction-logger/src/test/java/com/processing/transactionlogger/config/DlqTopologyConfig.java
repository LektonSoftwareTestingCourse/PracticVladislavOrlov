package com.processing.transactionlogger.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Тестовая топология dead-letter для poison-message теста (практика 6, задание 4).
 * <p>
 * {@code transaction-logger} декларирует основную очередь {@code transaction-log}
 * (с атрибутом {@code x-dead-letter-exchange}), но не создаёт сам DLX/DLQ — их
 * объявляет конфигурация Switch. Когда в тесте поднят только Transaction Logger,
 * DLX и DLQ нужно декларировать самостоятельно, иначе сообщение уйдёт в DLX без
 * привязки и потеряется.
 */
@Configuration
public class DlqTopologyConfig {

    @Bean
    public DirectExchange smpTransactionsDlx() {
        return new DirectExchange(RabbitMQConfig.DLX_EXCHANGE, true, false);
    }

    @Bean
    public Queue transactionLogDlq() {
        return QueueBuilder.durable(RabbitMQConfig.DLQ_QUEUE)
                .ttl(60_000)
                .build();
    }

    @Bean
    public Binding dlqBinding(DirectExchange smpTransactionsDlx, Queue transactionLogDlq) {
        return BindingBuilder.bind(transactionLogDlq)
                .to(smpTransactionsDlx)
                .with(RabbitMQConfig.DLQ_ROUTING_KEY);
    }
}
