# Карта системы СМП — 6 диаграмм (практика 3, часть «а»)

Все диаграммы построены по коду в `services/` и сверены с `docker-compose.yaml`.
Источник истины — код; расхождения с `docs/architecture.md` отмечены ниже и в
[`../report.md`](../report.md).

## Состав

| № | Файл | Тип | Что показывает |
|---|---|---|---|
| А1 | [`A1_c4_context.puml`](A1_c4_context.puml) | C4 Level 1 — Context | Граница СМП, внешние акторы и протоколы входа |
| А2 | [`A2_c4_container.puml`](A2_c4_container.puml) | C4 Level 2 — Container | Сервисы + PostgreSQL + RabbitMQ; sync HTTP/JDBC vs async AMQP |
| А3 | [`A3_c4_component.puml`](A3_c4_component.puml) | C4 Level 3 — Component | Внутренняя структура Authorization и Card Management |
| А4 | [`A4_sequence.puml`](A4_sequence.puml) | Sequence | Happy path, declined, reversal (rollback) — 3 диаграммы в файле |
| А5 | [`A5_rabbitmq_topology.puml`](A5_rabbitmq_topology.puml) | RabbitMQ topology | Exchange → queue → consumer, DLX/DLQ, confirms, outbox retry |
| А6 | [`A6_state_transition.puml`](A6_state_transition.puml) | State-transition | Card.status, Reservation/Transaction/Reversal, Outbox — 3 диаграммы в файле |

> Формат PlantUML: файл А4 содержит три `@startuml ... @enduml` блока (A4.1 happy
> path, A4.2 declined, A4.3 reversal), файл А6 — три блока (A6.1 Card,
> A6.2 Reservation + Transaction + Reversal, A6.3 Outbox).

## А1 — C4 Level 1: Context

**Чего не хватало в проекте.** Диаграммы C4 Level 1 в репозитории не было:
`docs/architecture.md` и `docs/architecture-diagram.puml` начинаются сразу с
контейнеров и не фиксируют, что именно является внешним актором, а что —
частью СМП; не указаны протоколы входа каждого актора.

**Что сделано.** Определена граница СМП (Web Dashboard, API Gateway, Transaction
Logger и все внутренние сервисы) и три внешних актора: терминал
(`terminal-simulator`), мерчант/эквайрер (`merchant-acquirer`), внешний BIN
Lookup (`bin-lookup`), плюс пользователь дашборда. Для каждого входа указан
протокол: терминал и мерчант — sync HTTP `POST /api/transactions` через Gateway
(терминал дополнительно напрямую ходит в Card Management за списком карт),
дашборд — REST через Gateway и WebSocket `/ws/transactions` к Transaction
Logger, BIN Lookup — sync HTTP `GET /api/bin/{bin}` из Authorization.
Зафиксировано, что внешнего банка-эмитента нет: `issuerId` определяется внутри
СМП.

**Подтверждение кодом.**
- Маршруты Gateway: `services/gateway/src/main/resources/application.yml:65-146`.
- Вход терминала: `services/terminal-simulator/src/main/java/com/processing/terminalsimulator/client/GatewayClient.java:29-46`, `services/terminal-simulator/src/main/resources/application.yml:1-6` (`gateway.url`, `card-management-url`).
- Вход мерчанта: `services/merchant-acquirer/src/main/java/com/processing/merchantacquirer/client/GatewayClient.java:56-115`.
- WebSocket: `services/transaction-logger/src/main/java/com/processing/transactionlogger/websocket/WebSocketConfig.java:28-35`; `docker-compose.yaml:342-366` (`LOGGER_WS_URL`).
- BIN Lookup: `services/authorization/src/main/java/com/processing/authorization/client/BinLookupClient.java:51-69`; `services/authorization/src/main/resources/application.yaml:14-17`.

## А2 — C4 Level 2: Container

**Чего не хватало в проекте.** В `docs/architecture-diagram.puml` и
`docs/architecture.md` есть схема контейнеров, но связи не размечены как
синхронные или асинхронные, не показаны publisher confirms/outbox-путь как
AMQP-связи, схема не сверена с `docker-compose.yaml`. В частности, не отражены
health-проверки Gateway, прямой вызов `terminal-simulator → card-management`,
синхронный вызов Switch → Merchant Acquirer за комиссией, WebSocket-связь
дашборда и профиль `observability`.

**Что сделано.** Построена схема из 10 прикладных сервисов + PostgreSQL +
RabbitMQ (по `docker-compose.yaml` без профиля `observability`; в задании
указано «11 сервисов» — расхождение зафиксировано). Каждая связь размечена:
- **sync HTTP**: эмуляторы/дашборд → Gateway; Gateway → Switch/Logger/CMS/
  симуляторы; Switch → Authorization/rollback и → Merchant Acquirer (`/fee`);
  Authorization → CMS (getCard/reserve/rollback) и → Bin Lookup;
- **sync JDBC**: Authorization (`limit_usage`, `rrn_seq`), Card Management
  (`cards`, `bin_issuers`, `reservations`, `reservation_rollbacks`,
  `outbox_event`), Transaction Logger (`transactions`), Notification Service
  (`card_notifications`), Merchant Acquirer (`merchants`, `terminals`,
  `acquirer_fee`);
- **async AMQP**: Switch → `smp.transactions`/`transaction.log` → Transaction
  Logger; Card Management (outbox) → `smp.card-events`/`card.*` → Notification
  Service; указаны exchange, routing key, очереди, DLX/DLQ;
- **WebSocket**: Dashboard → Transaction Logger `/ws/transactions`.
Добавлены health-проверки Gateway (`switch`, `authorization`,
`cardManagement`, `logger`) и пометки про rollback при сбое публикации и
outbox-процессор.

**Подтверждение кодом.**
- Gateway routes: `services/gateway/src/main/resources/application.yml:65-146`; фильтры `TransactionValidationFilter.java:47-84`, `TransactionRateLimitFilter.java:42-66`, `CircuitBreakerFilter.java:53-76`; health `HealthService.java:38-59`.
- Switch: `services/switch/src/main/java/com/processing/service/RouteService.java:55-99`, `AuthorizationClient.java:55-67,99-118`, `LoggerClient.java:38-51`, `MerchantAcquirerClient.java:38-61`, `config/RabbitMQConfig.java:22-88`, `application.yml:1-40`.
- Authorization: `AuthServiceImpl.java:43-176,223-246`, `CardManagementClientImpl.java:32-133`, `BinLookupClient.java:51-69`, `LimitUsageRepository.java:61-93`.
- Card Management: `CardServiceImpl.java:39-270`, `config/RabbitMQConfig.java:27-126`, `OutboxProcessor.java:21-26`, `OutboxEventProcessorImpl.java:32-54`, `application.properties:66-75`.
- Logger / Notification: `transaction-logger/.../RabbitMQConfig.java:20-56`, `TransactionLogListener.java:27-31`, `notification/.../RabbitMQConfig.java:22-84`, `CardEventListener.java:36-54`.
- Состав контейнеров: `docker-compose.yaml:4-366` (10 прикладных сервисов: gateway, card-management, switch, authorization, bin-lookup, notification-service, terminal-simulator, merchant-acquirer, transaction-logger, dashboard + postgres + rabbitmq; профиль `observability` — `autoscaler`, `prometheus`, `grafana`, `loki`, `promtail`).

## А3 — C4 Level 3: Component (Authorization, Card Management)

**Чего не хватало в проекте.** Компонентных диаграмм нет. В `services/*/README.md`
и `docs/architecture.md` нет внутренней структуры: какие классы реализуют
контроллеры, сервисы, HTTP-клиенты, репозитории, где именно публикуется outbox и
где выполняется JDBC.

**Что сделано.** Для Authorization показаны: `AuthControllerImpl` →
`AuthServiceImpl` → `CardManagementClientImpl` (RestClient) /
`BinLookupClient` (RestClient с таймаутами) / `LimitUsageRepository` (native SQL
upsert и `rrn_seq`) / `AuthorizationEventNotifierImpl` (локальный лог через
`AuthorizationLogEventListenerImpl`); отдельно `CleanupServiceImpl`
(`@Scheduled`) и `HealthServiceImpl`. Для Card Management показаны:
контроллеры (`CardController`, `CardGeneratorController`, `BinIssuerController`,
`CardManagementHealthController`) → `CardServiceImpl` / `CardGeneratorService` /
`BinIssuerServiceImpl` / `LuhnValidator` → репозитории-адаптеры
(`CardRepositoryPersistenceAdapter`, `ReservationRepositoryPersistenceAdapter`,
`ReservationRollbackRepositoryPersistenceAdapter`, `OutboxJpaAdapter`,
`BinIssuerJpaAdapter`) → PostgreSQL; событийная ветка
`CardEventNotifierImpl → OutboxEventProcessorImpl → outbox_event`, планировщик
`OutboxProcessor`, мапперы и `RabbitMQConfig`. Отмечено, что резервирование и
rollback используют `findByPanForUpdate` (`PESSIMISTIC_WRITE`), а `reserve`
вызывает `Card.startReservation` (проверка ACTIVE и баланса).

**Подтверждение кодом.**
- Authorization: `services/authorization/src/main/java/com/processing/authorization/controller/AuthControllerImpl.java:66-138`; `services/AuthServiceImpl.java:34-246`; `client/CardManagementClientImpl.java:24-134`; `client/BinLookupClient.java:21-78`; `repositories/LimitUsageRepository.java:23-119`; `events/AuthorizationEventNotifierImpl.java`; `listeners/AuthorizationLogEventListenerImpl.java`; `services/CleanupServiceImpl.java:18-44`; `services/HealthServiceImpl.java`; `application.yaml:9-38`; `db/migration/V3.1__create_rrn_seq.sql`.
- Card Management: `controllers/CardController.java:36-267`; `controllers/CardGeneratorController.java:30-48`; `controllers/BinIssuerController.java:29-100`; `controllers/CardManagementHealthController.java:20-33`; `services/CardServiceImpl.java:25-271`; `services/CardGeneratorService.java:41-121`; `services/OutboxProcessor.java:15-27`; `services/OutboxEventProcessorImpl.java:11-55`; `events/CardEventNotifierImpl.java:10-22`; `events/CardOutboxEvent.java`; `repositories/*.java`; `config/RabbitMQConfig.java:23-127`; `configuration/AppConfig.java`; `application.properties:1-75`; `db/migration/V5.1..V5.8`.

## А4 — Sequence (happy path, declined, reversal)

**Чего не хватало в проекте.** В `docs/architecture.md:63-105` есть только
happy-path sequence, причём он расходится с кодом: Bin Lookup нарисован до
чтения карты и как источник issuerId, не показаны проверки, `reserve`,
`limit_usage`, публикация в RabbitMQ и rollback; declined и reversal
отсутствуют.

**Что сделано.** Три диаграммы в `A4_sequence.puml`:
1. **A4.1 Happy path** — sync-цепочка Gateway → Switch (BIN-маршрутизация по
   `switch.bin-routing`) → Authorization (CMS getCard → Bin Lookup → проверки →
   атомарный `upsertLimitUsage` → `generateRRN`/`generateAuthCode` → CMS
   `reserve`) → ответ; затем **асинхронная «вилка»**: Switch публикует в
   `smp.transactions` (Logger) и Card Management через outbox публикует
   `CardServiceReserveEvent` в `smp.card-events` (Notification Service).
2. **A4.2 Declined** — пример `BLOCKED`: Authorization возвращает HTTP 403 +
   `DECLINED` `responseCode=05`, `declineReason=CARD_BLOCKED`; резервирование и
   `limit_usage` не выполняются; Switch принимает declined-тело и всё равно
   асинхронно логирует транзакцию в Logger; перечислены остальные ветки
   declined по `AuthServiceImpl`.
3. **A4.3 Reversal/rollback** — при сбое публикации в RabbitMQ для APPROVED
   Switch вызывает `POST /api/internal/rollback` → Authorization →
   Card Management `/rollback`: reservation `RESERVED → ROLLED_BACK`,
   `reservation_rollbacks`, возврат `available_balance`, outbox-событие
   `CardServiceRollbackEvent`; клиенту возвращается `DECLINED`
   `responseCode=96`. Зафиксировано: `mti=0400` (`AuthorizationRequest.forReversal`)
   в коде нигде не вызывается — reversal реализован через `RollbackRequest`;
   `rollback` не уменьшает `limit_usage`; `TransactionStatus` не имеет
   `ROLLED_BACK`.

**Подтверждение кодом.** `docs/architecture.md` (как объект сравнения);
`services/gateway/src/main/resources/application.yml:65-73`;
`services/switch/.../RouteService.java:55-99`, `AuthorizationClient.java:55-67,99-118`,
`LoggerClient.java:38-51`, `RoutingService.java:30-40`, `MerchantAcquirerClient.java:38-61`;
`services/authorization/.../AuthServiceImpl.java:43-176,223-246`,
`CardManagementClientImpl.java:32-133`, `BinLookupClient.java:51-69`,
`LimitUsageRepository.java:61-93`; `services/card-management/.../CardServiceImpl.java:198-227`,
`Card.java:116-188`, `Reservation.java:60-101`, `OutboxProcessor.java:21-26`,
`OutboxEventProcessorImpl.java:32-54`; `services/transaction-logger/.../TransactionLogListener.java:27-31`,
`TransactionService.java:71-110`; `services/notification-service/.../CardEventListener.java:36-54`.

## А5 — RabbitMQ-топология

**Чего не хватало в проекте.** В `docs/architecture.md:224-265` топология
описана текстом и таблицей, но не визуализирована; схема не показывает
binding-ключи, DLX/DLQ, TTL DLQ, аргументы очередей и outbox-retry.

**Что сделано.** Нарисованы обе независимые AMQP-шины:
- `smp.transactions` (topic) → binding `transaction.log` → `transaction-log` →
  `TransactionLogListener`; DLX `smp.transactions.dlx` (direct) → binding
  `transaction-log` → `transaction-log-dlq` (TTL 60 000 мс);
- `smp.card-events` (topic) → binding `card.*` → `card-notifications` →
  `CardEventListener`; DLX `smp.card-events.dlx` (direct) → binding
  `card-notifications` → `card-notifications-dlq` (TTL 60 000 мс).
Указаны `x-dead-letter-exchange`, `x-dead-letter-routing-key`, `x-max-delivery=3`
(в коде именно этот аргумент), publisher confirms (`publisher-confirm-type:
correlated`, `publisher-returns: true`) и outbox-процессор
(`@Scheduled(1000ms)`, `max-retry-count=3`, `PENDING/PROCESSED/FAILED`).
В заметках зафиксировано, что в коде нет 2-секундного таймаута подтверждения и
нет экспоненциального backoff у outbox.

**Подтверждение кодом.** `services/switch/.../config/RabbitMQConfig.java:22-88`,
`LoggerClient.java:38-51`, `RouteService.java:84-92`,
`services/switch/src/main/resources/application.yml:8-11,23-29`;
`services/transaction-logger/.../config/RabbitMQConfig.java:20-56`,
`TransactionLogListener.java:27-31`;
`services/card-management/.../config/RabbitMQConfig.java:27-126`,
`OutboxProcessor.java:21-26`, `OutboxEventProcessorImpl.java:32-54`,
`events/CardOutboxEvent.java`, `application.properties:66-75`;
`services/notification-service/.../config/RabbitMQConfig.java:22-84`,
`CardEventListener.java:36-54`.

## А6 — State-transition

**Чего не хватало в проекте.** Диаграммы состояний отсутствуют. В `docs/architecture.md`
статусы перечислены списком, но не показаны переходы, триггеры и ограничения;
жизненный цикл Transaction не описан.

**Что сделано.** Три диаграммы в `A6_state_transition.puml`:
1. **A6.1 Card.status** — `ACTIVE/INACTIVE/BLOCKED/EXPIRED/DELETED` (в коде
   `CardStatus` включает `DELETED`, которого нет в API-DTO `CardModelStatus`).
   Создание (`POST /api/cards` → ACTIVE; `generate` → 95% ACTIVE / 3% INACTIVE /
   2% BLOCKED), `PATCH` переводит в любой из ACTIVE/INACTIVE/BLOCKED/EXPIRED
   (переходы не валидируются `Card.withData`), `bulk-update` — массово,
   `DELETE` — soft delete в DELETED (`@SQLRestriction`, повторный delete → 409).
   Отмечено: ACTIVE → EXPIRED по дате автоматически не происходит; срок
   проверяется в Authorization отдельно.
2. **A6.2 Reservation + Transaction + Reversal** — `ReservationStatus`:
   `RESERVED → ROLLED_BACK` (повторный rollback → 409);
   `TransactionStatus`: только `APPROVED` / `DECLINED` (запись неизменяема,
   идемпотентность по `id`, конфликт → 409); `RollbackResponse`:
   `APPROVED(00)` / `DECLINED`. Явно зафиксировано расхождение с формулировкой
   задания: значения `ROLLED_BACK` в `TransactionStatus` и CHECK-ограничении
   `transactions` нет; reversal отражается в `ReservationStatus`.
3. **A6.3 Outbox** — `PENDING → PROCESSED` (успешная публикация) или
   `PENDING → FAILED` после исчерпания `max-retry-count=3`; повторные ошибки
   инкрементируют `retry_count` и остаются `PENDING`.

**Подтверждение кодом.** `services/card-management/.../models/CardStatus.java:3-9`,
`Card.java:116-128,168-188,196-217,228-260,289-294`, `CardEntity.java:22`,
`CardServiceImpl.java:39-70,143-171,230-264`, `CardGeneratorService.java:85-113`,
`controllers/CardController.java:168-204,256-266`, `mappers/CardStatusMapper.java`,
`configuration/GlobalExceptionHandler.java`,
`db/migration/V5.8__optimize_indexes_by_ignoring_unused_data.sql:6-11`;
`services/authorization/.../AuthServiceImpl.java:72-112,223-246`;
`services/common/.../dto/transactionlogger/TransactionStatus.java:6-12`,
`services/common/.../dto/authorization/RollbackResponse.java`;
`services/transaction-logger/.../service/TransactionService.java:71-110`,
`controller/InternalTransactionController.java:78-85`,
`db/migration/V1__create_transactions_table.sql:21`;
`services/card-management/.../models/ReservationStatus.java:3-6`,
`Reservation.java:60-101`, `CardServiceImpl.java:198-227`,
`db/migration/V5.3__init_reservations_table.sql`,
`db/migration/V5.4__init_reservations_rollbacks_table.sql`,
`db/migration/V5.6__drop_rrn_unique_index_add_composite_rrn_pan.sql`;
`services/card-management/.../models/OutboxEventDataStatus.java:3-7`,
`CardOutboxEventData.java:48-104`, `events/CardOutboxEvent.java`,
`events/CardEventNotifierImpl.java:15-21`, `services/OutboxProcessor.java:21-26`,
`services/OutboxEventProcessorImpl.java:32-54`,
`repositories/OutboxEventJpaRepository.java`, `repositories/OutboxJpaAdapter.java`,
`application.properties:66-67`,
`db/migration/V5.5__init_outbox_events_table.sql`.

## Ключевые расхождения «документация vs код»

| # | Утверждение в `docs/architecture.md` / ТЗ | Что в коде | Где |
|---|---|---|---|
| 1 | Publisher confirm с таймаутом 2s, при не-ACK — rollback | `publisher-confirm-type=correlated`, `publisher-returns=true`, но `LoggerClient` не передаёт `CorrelationData` и не ждёт confirm; `log()` возвращает `false` только при `AmqpException` | `switch/.../LoggerClient.java:38-51`, `application.yml:8-11` |
| 2 | Retry 3 попытки, затем DLQ; retry с exponential backoff | В очередях `x-max-delivery=3`; отдельной retry-очереди/TTL ретраев нет. У outbox — `max-retry-count=3` на тиках `@Scheduled(1000ms)` без backoff | `switch/.../RabbitMQConfig.java:42-49`, `card-management/.../OutboxEventProcessorImpl.java:48-54` |
| 3 | Authorization обогащает issuerId через Bin Lookup; при недоступности fallback | `BinLookupClient.getIssuerId()` вызывается после `getCard`, результат только логируется (`ifPresentOrElse`); `issuerId` в запрос к CMS не передаётся. Retry при 5xx в коде нет — один вызов с таймаутами 3s/5s | `AuthServiceImpl.java:65-70`, `BinLookupClient.java:51-69` |
| 4 | Sequence: Bin Lookup → CMS → проверки | Фактический порядок: CMS `getCard` → Bin Lookup → статус → срок → баланс → лимиты → CMS `reserve` | `AuthServiceImpl.java:43-176` |
| 5 | Reversal `mti=0400` | `AuthorizationRequest.forReversal("0400")` в коде не вызывается; используется `RollbackRequest {rrn, pan, amount}` через `POST /api/internal/rollback` | `common/.../AuthorizationRequest.java:83-86`, `AuthControllerImpl.java:118-138` |
| 6 | Reversal возвращает `limit_usage` (AUTH-B1-01) | `AuthServiceImpl.rollback()` вызывает только CMS `rollback`; `limit_usage` не уменьшается | `AuthServiceImpl.java:223-246` |
| 7 | Transaction status: APPROVED / DECLINED / ROLLED_BACK | `TransactionStatus` и CHECK в `transactions` содержат только `APPROVED` и `DECLINED`; `ROLLED_BACK` есть только у `ReservationStatus` | `TransactionStatus.java:6-12`, `V1__create_transactions_table.sql:21` |
| 8 | Card status: ACTIVE/INACTIVE/BLOCKED/EXPIRED | В домене `CardStatus` есть ещё `DELETED`; в API `CardModelStatus` — только 4 значения | `CardStatus.java:3-9`, `CardModelStatus.java:3-8` |
| 9 | 11 сервисов + PostgreSQL + RabbitMQ | В `docker-compose.yaml` без профиля `observability` — 10 прикладных сервисов + PostgreSQL + RabbitMQ (профиль добавляет autoscaler, prometheus, grafana, loki, promtail) | `docker-compose.yaml:4-426` |
| 10 | Очередь DLQ TTL 60s и «retry» | DLQ действительно TTL 60s, но consumer-а у DLQ нет; `x-max-delivery` — нестандартный аргумент (у quorum-очередей используется `x-delivery-limit`) | `RabbitMQConfig.java:42-77` |
