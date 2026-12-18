package com.processing.e2e.tests;

import io.restassured.response.Response;
import org.testng.annotations.Test;

import java.math.BigDecimal;
import java.time.Duration;

import static org.awaitility.Awaitility.await;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

/**
 * SC-001: Покупка APPROVED.
 *
 * <p>Три звена проверки:</p>
 * <ol>
 *   <li><b>Ответ</b> — status=APPROVED, responseCode=00, rrn и authCode непустые;</li>
 *   <li><b>Данные</b> — availableBalance уменьшился ровно на сумму, в limit_usage
 *       вырос daily_amount на ту же сумму, создан резерв;</li>
 *   <li><b>Асинхронный след</b> — транзакция доехала до Transaction Logger
 *       (через RabbitMQ), запись видна в БД.</li>
 * </ol>
 *
 * <p>Данные создаются внутри сценария: карта через {@code POST /api/cards}.</p>
 */
public class ApprovedPurchaseE2eTest extends BaseE2eTest {

    private static final long AMOUNT = 10_000L;

    @Test(description = "SC-001: покупка APPROVED — ответ, данные, асинхронный след")
    public void approvedPurchase() {
        // Звено 2 (данные): фиксируем баланс до покупки.
        String pan = createCard(1_000_000L);
        BigDecimal balanceBefore = readBalance(pan);

        // Звено 1 (ответ): авторизация через Gateway.
        Response response = authorize(pan, AMOUNT);

        assertEquals(response.getStatusCode(), 200, "Gateway должен вернуть 200");
        String status = response.jsonPath().getString("status");
        String responseCode = response.jsonPath().getString("responseCode");
        String rrn = response.jsonPath().getString("rrn");
        String authCode = response.jsonPath().getString("authCode");

        assertEquals(status, "APPROVED", "Ожидали APPROVED. " + responseDiagnostics(response));
        assertEquals(responseCode, "00", "Ожидали responseCode 00. " + responseDiagnostics(response));
        assertNotNull(rrn, "rrn не должен быть null");
        assertTrue(!rrn.isEmpty(), "rrn не должен быть пустым");
        assertNotNull(authCode, "authCode генерируется при APPROVED");

        // Звено 2 (данные): баланс уменьшился ровно на сумму, лимит вырос, резерв создан.
        assertDecimalEquals(balanceBefore.subtract(BigDecimal.valueOf(AMOUNT)), readBalance(pan),
                "Баланс должен уменьшиться ровно на сумму");
        assertDecimalEquals(BigDecimal.valueOf(AMOUNT), readDailyLimitUsage(pan),
                "daily_amount в limit_usage должен вырасти на сумму");
        assertEquals(countReservations(pan), 1, "Должен быть создан резерв");

        // Звено 3 (асинхронный след): транзакция появилась в Transaction Logger.
        await()
                .atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofSeconds(1))
                .until(() -> countTransactions(pan) >= 1);
        assertEquals(countTransactions(pan), 1, "В Logger должна быть ровно одна запись");
    }
}
