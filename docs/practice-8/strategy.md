# Финальная тестовая стратегия СМП (практика 8)

> **Артефакт №8.** Сверка намерений стратегии (практика 2) с фактами декабря.
> Ветка: `practice-8`. Покрывает части А (отчётность в CI), Б (нагрузочный smoke) и В (стратегия).
> Нагрузочный прогон и метрики — в [`load-report.md`](load-report.md); изображения — в [`img/`](img/).

---

## 1. Карта покрытия

Матрица «требование/сервис × уровень». Ячейка заполнена **только ссылками на артефакты**:
тест, прогон Actions, баг-репорт. Пустая ячейка = уровень не покрыт.

Легенда уровней: **U** — unit, **API** — API-тесты, **I** — интеграционные, **E2E** — сквозные, **N** — нагрузочный smoke.

| Требование / звено | Сервисы | U | API | I | E2E | N |
|---|---|:--:|:--:|:--:|:--:|:--:|
| Покупка APPROVED | switch, authorization, card-management, transaction-logger | [gateway/switch/…](.github/workflows/ci.yml) | [EndToEndApiTest](services/api-tests/src/test/java/com/processing/apitests/EndToEndApiTest.java) | [TransactionChainIT](services/integration-tests/src/test/java/com/processing/integration/TransactionChainIT.java) | [ApprovedPurchaseE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/ApprovedPurchaseE2eTest.java) | [load-report](load-report.md) |
| Отказ `51` (недостаточно средств) | card-management | [CardServiceImplTest](services/card-management/src/test/java/com/processing/cardmanagement/services/CardServiceImplTest.java) | [AuthorizationOutcomesApiTest](services/api-tests/src/test/java/com/processing/apitests/AuthorizationOutcomesApiTest.java) | [TransactionChainIT](services/integration-tests/src/test/java/com/processing/integration/TransactionChainIT.java) | [InsufficientFundsE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/InsufficientFundsE2eTest.java) → [BR-001](docs/practice-7/e2e-report.md) | [load-report](load-report.md) |
| Отказ `61` (превышен лимит) | authorization | [AuthServiceImplTest](services/authorization/src/test/java/com/processing/authorization/services/AuthServiceImplTest.java) | [AuthorizationOutcomesApiTest](services/api-tests/src/test/java/com/processing/apitests/AuthorizationOutcomesApiTest.java) | [TransactionChainIT](services/integration-tests/src/test/java/com/processing/integration/TransactionChainIT.java) | [LimitExceededE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/LimitExceededE2eTest.java) → [BR-002](docs/practice-7/e2e-report.md) | [load-report](load-report.md) |
| Возврат / rollback (идемпотентность) | card-management | [CardServiceImplTest](services/card-management/src/test/java/com/processing/cardmanagement/services/CardServiceImplTest.java) | [CardReserveApiTest](services/api-tests/src/test/java/com/processing/apitests/CardReserveApiTest.java) | [TransactionChainIT](services/integration-tests/src/test/java/com/processing/integration/TransactionChainIT.java) | [RollbackE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/RollbackE2eTest.java) → [BR-003](docs/practice-7/e2e-report.md) | [load-report](load-report.md) |
| Асинхронный след (Transaction Logger) | transaction-logger, RabbitMQ | — | [InternalLogApiTest](services/api-tests/src/test/java/com/processing/apitests/InternalLogApiTest.java) | [TransactionChainIT](services/integration-tests/src/test/java/com/processing/integration/TransactionChainIT.java) | [RabbitMQAsyncE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/RabbitMQAsyncE2eTest.java) | [load-report](load-report.md) |
| DLQ («отравленное» сообщение) | transaction-logger, RabbitMQ | [TransactionLoggerPoisonMessageIT](services/transaction-logger/src/test/java/com/processing/transactionlogger/listener/TransactionLoggerPoisonMessageIT.java) | — | — | [DeadLetterQueueE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/DeadLetterQueueE2eTest.java) | — |
| Rate limiter Gateway | gateway | [InMemoryRateLimiterTest](services/gateway/src/test/java/com/processing/gateway/ratelimit/InMemoryRateLimiterTest.java) | [GatewayRoutingApiTest](services/api-tests/src/test/java/com/processing/apitests/GatewayRoutingApiTest.java) | — | — | [load-report](load-report.md) |
| Маршрутизация BIN / issuer | switch, bin-lookup | [RouteServiceTest](services/switch/src/test/java/com/processing/service/RouteServiceTest.java) | [BinIssuerApiTest](services/api-tests/src/test/java/com/processing/apitests/BinIssuerApiTest.java) | — | [BinLookupE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/BinLookupE2eTest.java) | — |

**Источники ссылок:** unit/API/интеграционные прогоны — `.github/workflows/ci.yml`, `api-tests.yml`, `integration-tests.yml`;
E2E — `.github/workflows/e2e-tests.yml`; баг-репорты — `docs/practice-7/e2e-report.md`.

---

## 2. Карта рисков

Формат: событие → последствие; вероятность (В), влияние (И); обоснование одной фразой; привязка к тестам.

| # | Событие | Последствие | В | И | Обоснование | Закрывают тесты |
|---|---|---|---|:--:|:--:|---|
| R1 | Асинхронный след (Transaction Logger) не догоняет продюсера при пике | Потеря/задержка записей, «скрытая деградация» при зелёном ответе Gateway | Средняя | Высокое | Ответы Gateway не зависят от асинхронной записи; разрыв виден только по очередям | [RabbitMQAsyncE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/RabbitMQAsyncE2eTest.java), [load-report: лаг следа](load-report.md) |
| R2 | Повторное выполнение идемпотентной операции (rollback) | Двойной возврат средств, расхождение баланса | Средняя | Высокое | Обнаружен реальный дефект BR-003 на практике 7 | [RollbackE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/RollbackE2eTest.java), [CardServiceImplTest](services/card-management/src/test/java/com/processing/cardmanagement/services/CardServiceImplTest.java) |
| R3 | Ошибочное списание/резерв при отказе по недостатку средств | Баланс уходит в минус, создаётся резерв без покрытия | Средняя | Высокое | Реальный дефект BR-001 на практике 7 | [InsufficientFundsE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/InsufficientFundsE2eTest.java) |
| R4 | Порча счётчиков лимитов при отказе | `limit_usage` растёт, лимиты сжигаются молча | Средняя | Высокое | Реальный дефект BR-002 на практике 7 | [LimitExceededE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/LimitExceededE2eTest.java) |
| R5 | Нагрузка упирается в потолок Gateway / rate limiter | Доля отказов растёт, RPS падает ниже заданного | Низкая | Среднее | Rate limiter намеренно ограничивает >100 RPS (429) | [load-report: throughput/error](load-report.md) |
| R6 | «Отравленное» сообщение в очереди логирования | Загрязнение журнала, падение консьюмера | Низкая | Среднее | Обработка битых сообщений — отдельная ветка | [DeadLetterQueueE2eTest](services/e2e-tests/src/test/java/com/processing/e2e/tests/DeadLetterQueueE2eTest.java) |
| R7 | Флаки тестов из-за недетерминизма (порядок/время) | Ложные красные/зелёные, недостоверный тренд | Низкая | Низкое | Ожидания через Awaitility, двойной прогон интеграционных | [integration-tests.yml двойной прогон](.github/workflows/integration-tests.yml) |

---

## 3. Сводка дефектов

Баг-репорты практики 7, сгруппированы по severity и звеньям (ответ / данные / асинхронный след).
Полные карточки и доказательства — в [`docs/practice-7/e2e-report.md`](../practice-7/e2e-report.md).

### По severity

| ID | Severity | Priority | Заголовок (кратко) |
|---|---|---|---|
| BR-001 | Critical | P0 | При отказе `51` списывает средства и создаёт резерв |
| BR-002 | Major | P1 | При отказе `61` необоснованно растут счётчики `limit_usage` |
| BR-003 | Critical | P0 | Повторный rollback по тому же RRN возвращает средства дважды |

### По звеньям

| Звено | Дефекты | Комментарий |
|---|---|---|
| Ответ | BR-003 (повторный rollback → `200` вместо `409`) | Синхронный контракт нарушен, но ответ остаётся «успешным» |
| Данные | BR-001 (баланс в минус), BR-002 (порча `limit_usage`) | Ответ декларирует отказ, а состояние данных меняется неправомерно |
| Асинхронный след | — (внедрённых дефектов в практике 7 не выявлено) | SC-005 проходил на обеих сборках |

---

## 4. Метрики

- **Allure с историей:** ссылка на Actions run и артефакт `allure-report-*` / `allure-report-e2e` (добавить после 2 прогонов).
- **Тренд покрытия:** таблица «прогон → branch coverage по модулям» (≥3 запусков) и абзац выводов — заполняется по `jacoco-report-*` артефактам, см. раздел ниже.
- **Нагрузочный smoke:** профиль, факт против порога и интерпретация — в [`load-report.md`](load-report.md).

### Тренд покрытия (заполнить после ≥3 прогонов CI)

| Прогон (Actions run) | gateway | switch | authorization | card-management | transaction-logger |
|---|---|---|---|---|---|
| run #1 | … | … | … | … | … |
| run #2 | … | … | … | … | … |
| run #3 | … | … | … | … | … |

> **Выводы (черновик):** поставить место под абзац — куда движется покрытие, где жёлтые ромбики
> (непокрытые ветки), помнить закон Гудхарта: тренд читаем вместе с качеством тестов, а не как самоцель.

---

## 5. Что осталось непроверенным

| Пробел | Почему не проверено | Остаточный риск |
|---|---|---|
| Capacity / предел системы | Практика 8 — это smoke, не stress/soak | Порог деградации под сверхштатной нагрузкой неизвестен |
| Notification Service | Не входит в E2E-сценарии практики 7 (только unit/API? — проверить) | Поведение уведомлений под нагрузкой не подтверждено |
| Резервирование/отказоустойчивость инфраструктуры | Нет chaos/выключения нод в рамках курса | Поведение при потере одного из сервисов не покрыто |
| Взаимодействие нескольких сценариев одновременно | Нагрузка идёт только по happy-path | Конкуренция резервов/лимитов при смешанном профиле не проверена |

---

## 6. Рекомендации

| # | Пробел/риск | Действие | Ожидаемый эффект |
|---|---|---|---|
| 1 | Асинхронный след разрывается при пике (R1) | Добавить алерт на рост backlog очереди Transaction Logger (панель RabbitMQ Queues) | Раннее обнаружение «скрытой деградации», пока синхронная часть ещё зелёная |
| 2 | Только happy-path в нагрузке | Прогнать смешанный профиль (успех + `51`/`61` + rollback) | Подтвердить, что отказные ветки не портят данные под нагрузкой |
| 3 | Предел системы неизвестен | Отдельным прогоном найти «колено» RPS (поднять до отсечки rate limiter) | Численно зафиксировать запас до деградации |
| 4 | Тренд покрытия без учёта качества | Связать покрытие с конкретными дефектами практики 7 (BR-001..003) | Показать, что «дыры» в ветках — это реальные найденные баги, а не абстрактные ромбики |
| 5 | Нет алертинга на деградацию | Добавить порог на `External TPS` и p95 в Grafana | Превышение порога видно по дашборду до того, как вырастет error rate |

---

*Ссылки на прогоны, артефакты Allure и конкретные цифры добавляются по мере прогонов CI и нагрузки (до приёмки 18.12).*