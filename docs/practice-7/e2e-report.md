# E2E-отчёт: СМП

> Практика 7 «E2E-сценарии и баг-репорты». Модуль: `services/e2e-tests`.
> Отчёт заполняется по результатам прогонов: на обычной сборке и против `practice-7-bugs`.

## 1. Summary

| Всего сценариев | Пройдено (обычная сборка) | Упало (сборка с дефектами) | Оформлено баг-репортов |
|---|---|---|---|
| 5 | 5 | 3 | 3 |

Прогоны выполнены локально через Gateway (`http://localhost:8080`). Образы обычной сборки —
`ghcr.io/local/smp-*:latest` (собраны из репозитория). Дефектная сборка — замена трёх образов
по `docker-compose.practice-7-bugs.yml` (`ghcr.io/lektonsoftwaretestingcourse/smp-*:practice-7-bugs`).
Образы дефектной сборки публикуются только как `linux/amd64`, поэтому на arm64-хосте поднимаются
через эмуляцию (`--platform linux/amd64`). При каждом переключении том PostgreSQL пересоздавался
(`down -v`).

- Обычная сборка: **5/5 сценариев PASS** (`Tests run: 13, Failures: 0`).
- Сборка `practice-7-bugs`: **3 падения** — SC-002, SC-003, SC-004 (реальные внедрённые дефекты).
- SC-001 и SC-005 на дефектной сборке проходят. SC-005 на обычной сборке требует явного
  объявления DLQ-топологии (см. сценарий) — это инфраструктурное предусловие, не баг объекта.

Команды запуска:

```bash
# обычная сборка
docker compose up -d
# дефектная сборка (только amd64-образы)
docker compose -f docker-compose.yaml -f docker-compose.practice-7-bugs.yml up -d
# прогон тестов
mvn -B -f services/pom.xml -P e2e-tests test
```

## 2. Сценарии

> Каждый сценарий идёт через Gateway (`http://localhost:8080`), данные создаются внутри
> сценария (`POST /api/cards`), ожидания — только через Awaitility (`Thread.sleep` нет).
> Три звена: ответ (status/responseCode/rrn/authCode), данные (balance/limit_usage/
> reservations/transactions), асинхронный след (запись в Transaction Logger / DLQ).

### SC-001: Покупка APPROVED
- **Ответ:** `POST /api/transactions` → `status=APPROVED`, `responseCode=00`, `rrn` и `authCode` непустые.
- **Данные:** `availableBalance` уменьшился ровно на сумму; `daily_amount` в `limit_usage` вырос на сумму; создан резерв (`reservations`).
- **Асинхронный след:** запись появилась в Transaction Logger (`transactions`).
- **Результат:** обычная сборка **PASS**, сборка с дефектами **PASS**.

### SC-002: Отказ `51` (недостаточно средств)
- **Ответ:** `status=DECLINED`, `responseCode=51`.
- **Данные:** баланс не изменился; `limit_usage` не изменился; резерв не создан.
- **Асинхронный след:** отклонённая транзакция всё равно записана в Logger.
- **Результат:** обычная сборка **PASS**, сборка с дефектами **FAIL** (→ BR-001).

### SC-003: Отказ `61` (превышен лимит)
- **Ответ:** `status=DECLINED`, `responseCode=61` (карта с лимитом меньше суммы).
- **Данные:** баланс не изменился; `daily_amount`/`monthly_amount` не изменились; резерв не создан.
- **Асинхронный след:** отказ записан в Logger.
- **Результат:** обычная сборка **PASS**, сборка с дефектами **FAIL** (→ BR-002).

### SC-004: Возврат (`POST /api/cards/{pan}/rollback`)
- **Ответ:** первый rollback → `200`; повтор по тому же `rrn` → `409`.
- **Данные:** баланс восстановлен до значения до покупки; запись в `reservation_rollbacks`; повтор не возвращает деньги дважды.
- **Асинхронный след:** исходная покупка записана в Logger.
- **Результат:** обычная сборка **PASS**, сборка с дефектами **FAIL** (→ BR-003).

### SC-005: Технический — «отравленное» сообщение уходит в DLQ
- **Ответ:** RabbitMQ Management API подтверждает маршрутизацию (`routed=true`).
- **Данные:** журнал Logger не загрязнён битой записью.
- **Асинхронный след:** сообщение оказывается в очереди `transaction-log-dlq`.
- **Результат:** обычная сборка **PASS**, сборка с дефектами **PASS**.
- Примечание: очереди `transaction-log-dlq` и exchange `smp.transactions.dlx` объявляются
  идемпотентно в начале теста (предусловие), т.к. RabbitAdmin не создаёт DLQ-топологию на лету.

## 3. Прогон против сборки с дефектами

> Прогон: `docker compose -f docker-compose.yaml -f docker-compose.practice-7-bugs.yml up -d`,
> затем `mvn -f services/pom.xml -P e2e-tests test`.

| Проверка | Сценарий | Звено | Ожидали | Получили |
|---|---|---|---|---|
| Резерв при недостатке средств | SC-002, BR-001 | Данные | При `51` баланс не меняется, резерв не создаётся | Баланс ушёл в минус (−95000), создан резерв на 100000 |
| Счётчики после отказа по лимиту | SC-003, BR-002 | Данные | При `61` `limit_usage` не меняется | В `limit_usage` записано 100000 (лимит 1000) |
| Повтор полного возврата | SC-004, BR-003 | Ответ | Повтор rollback → `409`, деньги не возвращаются дважды | Повтор → `200`, баланс превысил начальный, две записи о возврате |

## 4. Баг-репорты

> По шаблону `docs/practice-7/bug-report-template.md` (8 полей). Заполняется по
> реальным падениям на сборке `practice-7-bugs`.

### BR-001: При отказе `51` покупка списывает средства и создаёт резерв

**1. ID:** `BR-001`

**2. Заголовок:** `card-management`: при отказе `INSUFFICIENT_FUNDS` ожидалось, что баланс не изменится и резерв не создастся, фактически баланс ушёл в минус и создан резерв.

**3. STR:**
- endpoint: `POST /api/transactions` (Gateway `http://localhost:8080`)
- тело запроса:
  ```json
  {"mti":"0100","stan":"001001","pan":"4000002242768875","processingCode":"000000",
   "amount":100000,"currencyCode":"643","transmissionDateTime":"2026-12-15T10:30:00Z",
   "terminalId":"TERM001001","merchantId":"MERCH0000000001","mcc":"5411","acquirerId":"ACQ001"}
  ```
- порядок: 1) создать карту с балансом `5000` и лимитами `500000000`/`1000000000`;
  2) отправить покупку на `100000` (больше баланса); 3) сверить баланс, резерв и `limit_usage` в БД.

**4. Ожидаемый результат:** HTTP 200, `DECLINED/51`, баланс остаётся `5000`, резервов и записей в `limit_usage` нет.

**5. Фактический результат:** HTTP 200, `DECLINED/51` (по ответу отказ корректен), но в БД:
- `cards.available_balance = -95000` (уменьшился до отрицательного вместо `5000`);
- создан резерв `reservations` на `100000` (RRN `634800000005`, статус `RESERVED`);
- в `limit_usage` записано `daily_amount = monthly_amount = 100000`.

**6. Severity:** `Critical`
**7. Priority:** `P0`

**8. Связанное требование и сценарий:** ТЗ Authorization п.2–3; связь со сценарием `SC-002` (звено «данные»).

#### Доказательства

Звено «ответ»:
```json
{"mti":"0100","stan":"001001","rrn":null,"authCode":null,
 "responseCode":"51","status":"DECLINED","declineReason":"INSUFFICIENT_FUNDS","processingTimeMs":107}
```

Звено «данные» (снимок БД после отказа, PAN `4000002242768875`):
```text
SELECT available_balance FROM cards WHERE pan='4000002242768875';
-- => -95000          (было 5000)

SELECT daily_amount, monthly_amount FROM limit_usage WHERE pan='4000002242768875';
-- => 100000.00 | 100000.00

SELECT reservation_amount, rrn, status FROM reservations WHERE pan='4000002242768875';
-- => 100000 | 634800000005 | RESERVED
```

Внедрённый дефект — в `Card.startReservation()` дефектной сборки убрана проверка
`availableBalance < amount → InsufficientFundsException`, поэтому резерв создаётся без проверки средств.

---

### BR-002: При отказе `61` счётчики `limit_usage` необоснованно увеличиваются

**1. ID:** `BR-002`

**2. Заголовок:** `authorization`: при отказе `EXCEEDS_AMOUNT_LIMIT` ожидалось, что `limit_usage` не изменится, фактически в счётчики записана сумма транзакции.

**3. STR:**
- endpoint: `POST /api/transactions` (Gateway)
- тело запроса:
  ```json
  {"mti":"0100","stan":"002001","pan":"4000003441630528","processingCode":"000000",
   "amount":100000,"currencyCode":"643","transmissionDateTime":"2026-12-15T10:30:00Z",
   "terminalId":"TERM002001","merchantId":"MERCH0000000001","mcc":"5411","acquirerId":"ACQ001"}
  ```
- порядок: 1) создать карту с балансом `100000000` и дневным лимитом `1000` (меньше суммы), месячным `2000`;
  2) отправить покупку на `100000`; 3) сверить `limit_usage` в БД.

**4. Ожидаемый результат:** HTTP 200, `DECLINED/61`, `limit_usage` пуст (счётчики не меняются).

**5. Фактический результат:** HTTP 200, `DECLINED/61` (ответ корректен), но в `limit_usage`
записано `daily_amount = monthly_amount = 100000` при дневном лимите `1000`.

**6. Severity:** `Major`
**7. Priority:** `P1`

**8. Связанное требование и сценарий:** ТЗ Authorization п.3; связь со сценарием `SC-003` (звено «данные»).

#### Доказательства

Звено «ответ»:
```json
{"mti":"0100","stan":"002001","rrn":null,"authCode":null,
 "responseCode":"61","status":"DECLINED","declineReason":"EXCEEDS_AMOUNT_LIMIT","processingTimeMs":49}
```

Звено «данные» (снимок БД после отказа, PAN `4000003441630528`):
```text
SELECT available_balance, daily_limit FROM cards WHERE pan='4000003441630528';
-- => 100000000 | 1000

SELECT daily_amount, monthly_amount FROM limit_usage WHERE pan='4000003441630528';
-- => 100000.00 | 100000.00     (должно быть пусто)
```

Внедрённый дефект — в `AuthServiceImpl.authorize()` дефектной сборки при отказе по лимиту
вызывается `upsertLimitUsage(..., 999999999999, 999999999999)` перед формированием ответа `61`,
что записывает расход в `limit_usage`.

---

### BR-003: Повторный возврат по тому же RRN возвращает средства дважды

**1. ID:** `BR-003`

**2. Заголовок:** `card-management`: при повторном `rollback` по тому же `rrn` ожидался HTTP `409` (уже возвращено), фактически вернулся `200` и средства начислены повторно.

**3. STR:**
- endpoints: `POST /api/transactions`, затем `POST /api/cards/{pan}/rollback`
- порядок: 1) создать карту с балансом `100000000`; 2) одобрить покупку на `10000`;
  3) выполнить rollback (HTTP 200); 4) выполнить повторный rollback по тому же `rrn`.

**4. Ожидаемый результат:** повторный rollback → HTTP `409`, баланс не превышает исходный, одна запись в `reservation_rollbacks`.

**5. Фактический результат:** повторный rollback → HTTP `200`, баланс стал `100010000`
(на 10000 больше исходного), в `reservation_rollbacks` две записи на один резерв.

**6. Severity:** `Critical`
**7. Priority:** `P0`

**8. Связанное требование и сценарий:** ТЗ Card Management п.5; связь со сценарием `SC-004` (звено «ответ»).

#### Доказательства

Звено «ответ»:
```json
// первый rollback: HTTP 200, availableBalance=100000000
// повторный rollback: HTTP 200, availableBalance=100010000  (ожидался 409)
```

Звено «данные» (снимок БД, PAN `4000003661715744`, RRN `634800000006`):
```text
SELECT available_balance FROM cards WHERE pan='4000003661715744';
-- => 100010000        (превышает исходный 100000000 на 10000)

SELECT rrn, status FROM reservations WHERE pan='4000003661715744';
-- => 634800000006 | ROLLED_BACK

SELECT COUNT(*) FROM reservation_rollbacks WHERE pan='4000003661715744';
-- => 2                (задвоение возврата по одному резерву)
```

Внедрённый дефект — в `Reservation.rollback()` дефектной сборки убрана проверка
`status == ROLLED_BACK → RollbackAlreadySatisfiedException`, поэтому повторный возврат
не отклоняется.
