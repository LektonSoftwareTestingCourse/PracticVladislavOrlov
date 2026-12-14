package com.processing.cardmanagement.repositories;

import com.processing.cardmanagement.mappers.CardExpiryDateMapper;
import com.processing.cardmanagement.mappers.CardPersistenceMapper;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

/**
 * Тестовая конфигурация, которая подключает только персистентные MapStruct-мапперы.
 * <p>
 * {@code @DataJpaTest} сканирует только JPA-слой, поэтому MapStruct-мапперы
 * ({@code @Mapper} с {@code componentModel = "spring"}) не попадают в контекст.
 * Обычный {@code @ComponentScan} по пакету {@code mappers} подтянул бы и REST/outbox
 * мапперы, требующие лишних бинов. Здесь сканирование ограничено фильтром
 * {@code ASSIGNABLE_TYPE}, чтобы зарегистрировать только {@link CardPersistenceMapper}
 * и используемый им {@link CardExpiryDateMapper}.
 */
@Configuration
@ComponentScan(
    basePackages = "com.processing.cardmanagement.mappers",
    useDefaultFilters = false,
    includeFilters = @ComponentScan.Filter(
        type = FilterType.ASSIGNABLE_TYPE,
        classes = {CardPersistenceMapper.class, CardExpiryDateMapper.class}
    )
)
public class MapperConfig {
}
