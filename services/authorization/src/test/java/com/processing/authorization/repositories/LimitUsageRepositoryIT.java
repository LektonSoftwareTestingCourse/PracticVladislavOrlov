package com.processing.authorization.repositories;

import com.processing.authorization.entities.LimitUsage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Интеграционный тест атомарного upsert лимитов (практика 6, задание 2).
 * <p>
 * Проверяет {@link LimitUsageRepository#upsertLimitUsage} на настоящем PostgreSQL
 * в контейнере Testcontainers: первый upsert создаёт запись, повторный — атомарно
 * наращивает суммы, а превышение дневного лимита отклоняется без изменения состояния.
 * <p>
 * В отличие от практики 4, где метод мокался, здесь он выполняется как есть — нативный
 * {@code INSERT ... ON CONFLICT} реальной СУБД. Схема Authorization создаётся Hibernate
 * ({@code ddl-auto}), Flyway управляет только {@code rrn_seq} (V3.1).
 */
@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
class LimitUsageRepositoryIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private LimitUsageRepository repository;

    @PersistenceContext
    private EntityManager entityManager;

    private static final AtomicLong PAN_SEQ = new AtomicLong(1_000_000);

    private static final BigDecimal DAILY_LIMIT = new BigDecimal("1000");
    private static final BigDecimal MONTHLY_LIMIT = new BigDecimal("5000");

    @BeforeEach
    void cleanUp() {
        entityManager.createNativeQuery(
            "TRUNCATE TABLE limit_usage RESTART IDENTITY CASCADE"
        ).executeUpdate();
    }

    @Test
    void firstUpsertCreatesRecordAndReturnsSuccess() {
        String pan = uniquePan();
        LocalDate date = LocalDate.now();

        int updated = repository.upsertLimitUsage(
            pan, date, new BigDecimal("100"), DAILY_LIMIT, MONTHLY_LIMIT);

        assertThat(updated).isEqualTo(1);

        List<LimitUsage> records = limitUsageByPan(pan);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getPan()).isEqualTo(pan);
        assertThat(records.get(0).getUsageDate()).isEqualTo(date);
        assertThat(records.get(0).getDailyAmount()).isEqualByComparingTo("100");
        assertThat(records.get(0).getMonthlyAmount()).isEqualByComparingTo("100");
    }

    @Test
    void repeatedUpsertIncrementsAmountsAtomicallyWithoutDuplicates() {
        String pan = uniquePan();
        LocalDate date = LocalDate.now();

        assertThat(repository.upsertLimitUsage(pan, date, new BigDecimal("100"), DAILY_LIMIT, MONTHLY_LIMIT))
            .isEqualTo(1);
        assertThat(repository.upsertLimitUsage(pan, date, new BigDecimal("200"), DAILY_LIMIT, MONTHLY_LIMIT))
            .isEqualTo(1);

        List<LimitUsage> records = limitUsageByPan(pan);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getDailyAmount()).isEqualByComparingTo("300");
        assertThat(records.get(0).getMonthlyAmount()).isEqualByComparingTo("300");
    }

    @Test
    void upsertExceedingDailyLimitIsRejectedAndStateUnchanged() {
        String pan = uniquePan();
        LocalDate date = LocalDate.now();

        assertThat(repository.upsertLimitUsage(pan, date, new BigDecimal("100"), new BigDecimal("500"), MONTHLY_LIMIT))
            .isEqualTo(1);

        // 100 (уже накоплено) + 500 > дневного лимита 500 → обновление отклоняется.
        int rejected = repository.upsertLimitUsage(pan, date, new BigDecimal("500"), new BigDecimal("500"), MONTHLY_LIMIT);

        assertThat(rejected).isZero();
        List<LimitUsage> records = limitUsageByPan(pan);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getDailyAmount()).isEqualByComparingTo("100");
        assertThat(records.get(0).getMonthlyAmount()).isEqualByComparingTo("100");
    }

    @SuppressWarnings("unchecked")
    private List<LimitUsage> limitUsageByPan(String pan) {
        return entityManager
            .createQuery("select lu from LimitUsage lu where lu.pan = :pan", LimitUsage.class)
            .setParameter("pan", pan)
            .getResultList();
    }

    private static String uniquePan() {
        return "400000" + String.format("%010d", PAN_SEQ.getAndIncrement());
    }
}
