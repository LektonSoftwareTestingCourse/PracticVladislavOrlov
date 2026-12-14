package com.processing.cardmanagement.repositories;

import com.processing.cardmanagement.exceptions.PanCollisionException;
import com.processing.cardmanagement.models.Card;
import com.processing.cardmanagement.models.CardStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Интеграционный тест персистентности карт (практика 6, задание 1).
 * <p>
 * Проверяет стык {@link CardRepository} с настоящим PostgreSQL в контейнере
 * Testcontainers: round-trip сохранения/чтения, частичный уникальный индекс
 * {@code uk_cards_pan} (миграция V5.8) и применение миграций V5.1–V5.8
 * на чистой БД.
 */
@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=none",
    "spring.flyway.enabled=true"
})
@Import({CardRepositoryPersistenceAdapter.class, MapperConfig.class})
class CardRepositoryIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private CardRepository repository;

    @PersistenceContext
    private EntityManager entityManager;

    private static final AtomicLong PAN_SEQ = new AtomicLong(1_000_000);

    @BeforeEach
    void cleanUp() {
        entityManager.createNativeQuery(
            "TRUNCATE TABLE cards RESTART IDENTITY CASCADE"
        ).executeUpdate();
    }

    @Test
    void roundTripShouldPreserveCardFields() {
        Card card = newCard(uniquePan());

        Card saved = repository.create(card);
        Optional<Card> found = repository.findByPan(card.pan());

        assertThat(found).isPresent();
        assertThat(found.get().pan()).isEqualTo(card.pan());
        assertThat(found.get().bin()).isEqualTo(card.bin());
        assertThat(found.get().cardholderName()).isEqualTo(card.cardholderName());
        assertThat(found.get().expiryDate()).isEqualTo(card.expiryDate());
        assertThat(found.get().status()).isEqualTo(CardStatus.ACTIVE);
        assertThat(found.get().currencyCode()).isEqualTo(card.currencyCode());
        assertThat(found.get().availableBalance()).isEqualByComparingTo(card.availableBalance());
        assertThat(saved.id()).isNotNull();
    }

    @Test
    void secondActiveCardWithSamePanShouldCollide() {
        String pan = uniquePan();
        repository.create(newCard(pan));

        assertThatThrownBy(() -> repository.create(newCard(pan)))
            .isInstanceOf(PanCollisionException.class);
    }

    @Test
    void panOfDeletedCardCanBeReused() {
        String pan = uniquePan();
        Card active = repository.create(newCard(pan));

        // Переводим карту в DELETED — частичный индекс V5.8 исключает её из уникальности.
        // Flush обязателен: Hibernate пишет INSERT нового PAN раньше UPDATE на DELETED,
        // иначе новая карта в момент INSERT ещё конфликтует с активной.
        repository.update(active.deleted());
        entityManager.flush();

        Card reused = repository.create(newCard(pan));

        assertThat(reused.pan()).isEqualTo(pan);
        assertThat(repository.findByPan(pan)).isPresent();
    }

    private static Card newCard(String pan) {
        return new Card(
            UUID.randomUUID(),
            pan,
            pan.substring(0, 6),
            "IVAN IVANOV",
            YearMonth.now().plusYears(3),
            CardStatus.ACTIVE,
            "643",
            new BigDecimal("15000000"),
            new BigDecimal("300000000"),
            new BigDecimal("1000000"),
            "ISS001"
        );
    }

    private static String uniquePan() {
        return "400000" + String.format("%010d", PAN_SEQ.getAndIncrement());
    }
}
