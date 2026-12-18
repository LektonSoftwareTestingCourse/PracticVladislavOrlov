package com.processing.e2e.tests;

import io.restassured.response.Response;
import org.testng.annotations.Test;

import java.math.BigDecimal;
import java.time.Duration;

import static org.awaitility.Awaitility.await;
import static org.testng.Assert.assertEquals;

/**
 * SC-002: Отказ 51 — недостаточно средств.
 *
 * <p>Три звена проверки:</p>
 * <ol>
 *   <li><b>Ответ</b> — status=DECLINED, responseCode=51;</li>
 *   <li><b>Данные</b> — availableBalance не изменился, лимит не изменился,
 *       резерв НЕ создан;</li>
 *   <li><b>Асинхронный след</b> — отклонённая транзакция всё равно логируется
 *       в Transaction Logger (с отрицательным решением).</li>
 * </ol>
 */
public class InsufficientFundsE2eTest extends BaseE2eTest {

    private static final long BALANCE = 5_000L;
    private static final long AMOUNT = 100_000L;

    @Test(description = "SC-002: отказ 51 (недостаточно средств) — ответ, данные, след")
    public void insufficientFundsDeclined() {
        // Данные внутри сценария: баланса хватает только на 50 ₽.
        String pan = createCard(BALANCE);
        BigDecimal balanceBefore = readBalance(pan);

        // Звено 1 (ответ).
        Response response = authorize(pan, AMOUNT);

        assertEquals(response.getStatusCode(), 200, "Gateway должен вернуть 200");
        assertEquals(response.jsonPath().getString("status"), "DECLINED",
                "Ожидали DECLINED. " + responseDiagnostics(response));
        assertEquals(response.jsonPath().getString("responseCode"), "51",
                "Ожидали responseCode 51 (Insufficient Funds). " + responseDiagnostics(response));

        // Звено 2 (данные): ничего не изменилось, резерва нет.
        assertDecimalEquals(balanceBefore, readBalance(pan), "Баланс не должен измениться");
        assertDecimalEquals(BigDecimal.ZERO, readDailyLimitUsage(pan), "Лимит не должен измениться");
        assertEquals(countReservations(pan), 0, "Резерв не должен создаваться");

        // Звено 3 (асинхронный след): отклонённая транзакция попадает в Logger.
        await()
                .atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofSeconds(1))
                .until(() -> countTransactions(pan) >= 1);
        assertEquals(countTransactions(pan), 1, "В Logger должна быть запись об отказе");
    }
}
