package com.processing.e2e.tests;

import io.restassured.RestAssured;
import io.restassured.response.Response;
import org.testng.annotations.Test;

import java.math.BigDecimal;
import java.time.Duration;

import static org.awaitility.Awaitility.await;
import static org.testng.Assert.assertEquals;

/**
 * SC-004: Возврат средств ({@code POST /api/cards/{pan}/rollback}).
 *
 * <p>Три звена проверки:</p>
 * <ol>
 *   <li><b>Ответ</b> — первый rollback возвращает 200, повтор по тому же rrn — 409
 *       (средства уже возвращены);</li>
 *   <li><b>Данные</b> — availableBalance восстановлен до значения до покупки,
 *       зафиксирован reservation_rollbacks, повтор не возвращает деньги дважды;</li>
 *   <li><b>Асинхронный след</b> — исходная покупка логируется в Transaction Logger.</li>
 * </ol>
 */
public class RollbackE2eTest extends BaseE2eTest {

    private static final long AMOUNT = 10_000L;

    @Test(description = "SC-004: возврат — баланс восстановлен, повтор по rrn не отдаёт деньги дважды")
    public void rollbackRestoresBalanceOnce() {
        String pan = createCard(1_000_000L);
        BigDecimal balanceBefore = readBalance(pan);

        // Покупка APPROVED.
        Response purchase = authorize(pan, AMOUNT);
        assertEquals(purchase.jsonPath().getString("status"), "APPROVED",
                "Покупка должна быть APPROVED. " + responseDiagnostics(purchase));
        String rrn = purchase.jsonPath().getString("rrn");
        assertEquals(rrn == null || rrn.isEmpty(), false, "rrn не должен быть пустым");

        // Проверяем, что асинхронный след покупки появился (звено 3).
        await()
                .atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofSeconds(1))
                .until(() -> countTransactions(pan) >= 1);

        // Звено 1 (ответ) — первый rollback успешен.
        Response rollback = rollback(pan, rrn, AMOUNT);
        assertEquals(rollback.getStatusCode(), 200, "Первый rollback должен вернуть 200");

        // Звено 2 (данные) — баланс восстановлен.
        assertDecimalEquals(balanceBefore, readBalance(pan),
                "Баланс должен восстановиться до значения до покупки");
        assertEquals(countRollbacks(pan), 1, "Должна быть одна запись в reservation_rollbacks");

        // Повтор по тому же rrn — 409, деньги не возвращаются дважды.
        Response repeat = rollback(pan, rrn, AMOUNT);
        assertEquals(repeat.getStatusCode(), 409,
                "Повтор rollback по тому же rrn должен вернуть 409 (уже возвращено)");
        assertDecimalEquals(balanceBefore, readBalance(pan),
                "Повтор не должен возвращать деньги дважды");
        assertEquals(countRollbacks(pan), 1, "Запись rollback не должна задваиваться");
    }

    private static Response rollback(String pan, String rrn, long amount) {
        String body = "{\"rrn\":\"" + rrn + "\",\"amount\":" + amount + ",\"pan\":\"" + pan + "\"}";
        return RestAssured
                .given()
                .baseUri(GATEWAY)
                .contentType("application/json")
                .body(body)
                .when()
                .post("/api/cards/" + pan + "/rollback");
    }
}
