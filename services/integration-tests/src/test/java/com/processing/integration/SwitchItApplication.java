package com.processing.integration;

import com.processing.config.SwitchProperties;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Тестовая точка входа Switch с ограниченным сканированием компонентов.
 * <p>
 * Основной {@code Application} Switch лежит в пакете {@code com.processing}, поэтому
 * его {@code @SpringBootApplication} сканирует и все остальные сервисы
 * ({@code com.processing.authorization} и т.д.), когда они попадают на общий
 * classpath интеграционного модуля. Это тестовая копия, ограничивающая сканирование
 * только компонентами самого Switch и общим модулем {@code common}.
 */
@SpringBootApplication(scanBasePackages = {
    "com.processing.config",
    "com.processing.controller",
    "com.processing.dto",
    "com.processing.exception",
    "com.processing.service",
    "com.processing.common"
})
@EnableConfigurationProperties(SwitchProperties.class)
public class SwitchItApplication {
}
