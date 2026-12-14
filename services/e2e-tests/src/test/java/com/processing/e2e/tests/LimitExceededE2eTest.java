package com.processing.e2e.tests;

import io.restassured.response.Response;
import org.testng.annotations.Test;

import java.math.BigDecimal;
import java.time.Duration;

import static org.awaitility.Awaitility.await;
import static org.testng.Assert.assertEquals;

/**
 * SC-003: Отказ 61 — превышен лимит.
 *
 * <p>Карта создаётся с дневным лимитом меньше суммы транзакции, но с балансом,
 * которого хватает на покупку. Ожидается отказ именно по лимиту.</p>
 *
 * <p>Три звена проверки:</p>
 * <ol>
 *   <li><b>Ответ</b> — status=DECLINED, responseCode=61;</li>
 *   <li><b>Данные</b> — availableBalance не изменился, daily/monthly_amount
 *       в limit_usage не изменились (остались 0), резерв не создан;</li>
 *   <li><b>Асинхронный след</b> — отклонённая транзакция логируется в Logger.</li>
 * </ol>
 */
public class LimitExceededE2eTest extends BaseE2eTest {

    private static final long BALANCE = 1_000_000L;
    private static final long DAILY_LIMIT = 1_000L;     // дневной лимит 10 ₽
    private static final long MONTHLY_LIMIT = 2_000L;   // месячный лимит 20 ₽
    private static final long AMOUNT = 100_000L;        // сумма 1000 ₽ > дневного лимита

    @Test(description = "SC-003: отказ 61 (превышен лимит) — ответ, данные, след")
    public void limitExceededDeclined() {
        String pan = createCard(BALANCE, DAILY_LIMIT, MONTHLY_LIMIT);
        BigDecimal balanceBefore = readBalance(pan);

        // Звено 1 (ответ).
        Response response = authorize(pan, AMOUNT);

        assertEquals(response.getStatusCode(), 200, "Gateway должен вернуть 200");
        assertEquals(response.jsonPath().getString("status"), "DECLINED",
                "Ожидали DECLINED. " + responseDiagnostics(response));
        assertEquals(response.jsonPath().getString("responseCode"), "61",
                "Ожидали responseCode 61 (Exceeds Amount Limit). " + responseDiagnostics(response));

        // Звено 2 (данные): баланс и счётчики лимитов не изменились, резерва нет.
        assertDecimalEquals(balanceBefore, readBalance(pan), "Баланс не должен измениться");
        assertDecimalEquals(BigDecimal.ZERO, readDailyLimitUsage(pan),
                "daily_amount не должен измениться при отказе по лимиту");
        assertDecimalEquals(BigDecimal.ZERO, readMonthlyLimitUsage(pan),
                "monthly_amount не должен измениться при отказе по лимиту");
        assertEquals(countReservations(pan), 0, "Резерв не должен создаваться");

        // Звено 3 (асинхронный след): отказ логируется в Logger.
        await()
                .atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofSeconds(1))
                .until(() -> countTransactions(pan) >= 1);
        assertEquals(countTransactions(pan), 1, "В Logger должна быть запись об отказе");
    }
}
