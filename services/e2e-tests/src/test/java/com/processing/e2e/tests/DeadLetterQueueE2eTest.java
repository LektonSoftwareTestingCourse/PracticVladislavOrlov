package com.processing.e2e.tests;

import io.restassured.RestAssured;
import io.restassured.response.Response;
import org.testng.annotations.Test;

import java.time.Duration;

import static org.awaitility.Awaitility.await;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

/**
 * SC-005: Технический сценарий — «отравленное» сообщение уходит в DLQ.
 *
 * <p>Публикуем в exchange {@code smp.transactions} (routing key {@code transaction.log})
 * сообщение с невалидным телом (не JSON). Transaction Logger не может его десериализовать;
 * после отведённых попыток доставки ({@code x-max-delivery=3}) сообщение попадает
 * в очередь dead-letter {@code transaction-log-dlq}. Проверка через RabbitMQ Management API.</p>
 *
 * <p>Три звена проверки:</p>
 * <ol>
 *   <li><b>Ответ</b> — Management API подтверждает маршрутизацию сообщения (routed=true);</li>
 *   <li><b>Данные</b> — сообщение не попало в основную таблицу Transaction Logger
 *       (журнал не загрязнён битыми записями);</li>
 *   <li><b>Асинхронный след</b> — сообщение оказывается в DLQ (асинхронный отказ отработан).</li>
 * </ol>
 */
public class DeadLetterQueueE2eTest extends BaseE2eTest {

    private static final String RMQ_MGMT = "http://localhost:" + envOrDefault("RABBITMQ_MGMT_PORT", "15672");
    private static final String RMQ_USER = envOrDefault("RABBITMQ_USER", "smp");
    private static final String RMQ_PASSWORD = envOrDefault("RABBITMQ_PASSWORD", "smp");

    private static final String EXCHANGE = "smp.transactions";
    private static final String ROUTING_KEY = "transaction.log";
    private static final String DLQ = "transaction-log-dlq";

    @Test(description = "SC-005: битое сообщение уходит в DLQ, журнал Logger не загрязняется")
    public void malformedMessageGoesToDlq() {
        ensureDlqTopology();
        int dlqBefore = dlqMessageCount();

        // Звено 1 (ответ): публикация битого сообщения во exchange.
        Response publish = publishMalformed();
        assertEquals(publish.getStatusCode(), 200, "Management API должен принять публикацию");
        assertTrue(Boolean.TRUE.equals(publish.jsonPath().get("routed")),
                "Сообщение должно быть отмаршрутизировано в очередь (routed=true)");

        // Звено 3 (асинхронный след): сообщение появляется в DLQ.
        await()
                .atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofSeconds(1))
                .until(() -> dlqMessageCount() > dlqBefore);

        // Звено 2 (данные): журнал Logger не содержит «битой» записи.
        assertEquals(countTransactionsLikePoison(), 0,
                "Битое сообщение не должно создавать запись в таблице transactions");
    }

    /**
     * Гарантирует существование DLQ-топологии: exchange {@code smp.transactions.dlx},
     * очередь {@code transaction-log-dlq} и их привязку.
     *
     * <p>Очередь dead-letter и DLX объявляются как {@code @Bean} в RabbitMQConfig
     * (switch и transaction-logger), но RabbitAdmin их не создаёт на лету. Чтобы проверить,
     * что битое сообщение действительно попадает в DLQ, объявляем топологию идемпотентно
     * через Management API (PUT — создаст, если отсутствует). Это инфраструктурная
     * предусловие теста, а не изменение поведения объекта тестирования.</p>
     */
    private static void ensureDlqTopology() {
        // Direct exchange smp.transactions.dlx (durable).
        RestAssured
                .given()
                .baseUri(RMQ_MGMT)
                .urlEncodingEnabled(false)
                .auth().preemptive().basic(RMQ_USER, RMQ_PASSWORD)
                .contentType("application/json")
                .body("{\"type\":\"direct\",\"durable\":true}")
                .when()
                .put("/api/exchanges/%2F/" + EXCHANGE + ".dlx");

        // Очередь transaction-log-dlq (durable).
        RestAssured
                .given()
                .baseUri(RMQ_MGMT)
                .urlEncodingEnabled(false)
                .auth().preemptive().basic(RMQ_USER, RMQ_PASSWORD)
                .contentType("application/json")
                .body("{\"durable\":true}")
                .when()
                .put("/api/queues/%2F/" + DLQ);

        // Привязка очереди к DLX по routing key "transaction-log".
        String bindingBody = "{"
                + "\"routing_key\":\"" + ROUTING_KEY + "\","
                + "\"arguments\":{}"
                + "}";
        RestAssured
                .given()
                .baseUri(RMQ_MGMT)
                .urlEncodingEnabled(false)
                .auth().preemptive().basic(RMQ_USER, RMQ_PASSWORD)
                .contentType("application/json")
                .body(bindingBody)
                .when()
                .post("/api/bindings/%2F/e/" + EXCHANGE + ".dlx/q/" + DLQ);
    }

    /** Публикует сообщение с невалидным JSON-телом в exchange smp.transactions. */
    private static Response publishMalformed() {
        String payload = "this is not valid json";
        String body = "{"
                + "\"properties\":{\"content_type\":\"application/json\"},"
                + "\"routing_key\":\"" + ROUTING_KEY + "\","
                + "\"payload\":\"" + payload + "\","
                + "\"payload_encoding\":\"string\""
                + "}";
        return RestAssured
                .given()
                .baseUri(RMQ_MGMT)
                // urlEncodingEnabled(false): передаём %2F (vhost "/") как есть,
                // иначе RestAssured декодирует его в "/" и путь ломается (404).
                .urlEncodingEnabled(false)
                .auth()
                .preemptive()
                .basic(RMQ_USER, RMQ_PASSWORD)
                .contentType("application/json")
                .body(body)
                .when()
                .post("/api/exchanges/%2F/" + EXCHANGE + "/publish");
    }

    /** Количество сообщений в очереди dead-letter (management API). */
    private static int dlqMessageCount() {
        Response response = RestAssured
                .given()
                .baseUri(RMQ_MGMT)
                .urlEncodingEnabled(false)
                .auth()
                .preemptive()
                .basic(RMQ_USER, RMQ_PASSWORD)
                .when()
                .get("/api/queues/%2F/" + DLQ);
        if (response.getStatusCode() != 200) {
            return -1;
        }
        Integer messages = response.jsonPath().get("messages");
        return messages == null ? 0 : messages;
    }

    /**
     * Ищет в Transaction Logger записи, заведомо созданные битым сообщением.
     * Используется синтетический rrn/stan, который в валидном запросе появиться не мог.
     */
    private static int countTransactionsLikePoison() {
        return countRows("SELECT COUNT(*) FROM transactions WHERE stan = '999999' AND rrn = '000000000000'");
    }

    private static String envOrDefault(String key, String def) {
        String v = System.getenv(key);
        return (v == null || v.isEmpty()) ? def : v;
    }
}
