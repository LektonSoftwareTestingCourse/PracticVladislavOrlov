package com.processing.e2e.tests;

import io.restassured.RestAssured;
import io.restassured.response.Response;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.testng.Assert.fail;

/**
 * Базовый класс E2E-сценариев практики 7.
 *
 * <p>Обеспечивает общие константы (адреса Gateway, общей PostgreSQL), утилиты
 * чтения звена «данные» из БД (balance / limit_usage / reservations /
 * reservation_rollbacks / transactions) и вспомогательные методы: создание карты
 * и отправка авторизации через Gateway, как реальный клиент.</p>
 *
 * <p>Каждый сценарий проверяет три звена: ответ (status/responseCode/rrn/authCode),
 * данные (деньги и записи в БД), асинхронный след (транзакция в Transaction Logger).</p>
 *
 * <p>Данные каждого сценария изолированы: карта создаётся внутри теста через
 * {@code POST /api/cards} с уникальными PAN/STAN/terminalId, поэтому набор
 * выдерживает повторный и произвольный порядок прогона.</p>
 */
public abstract class BaseE2eTest {

    protected static final String GATEWAY = "http://localhost:8080";

    /** Параметры подключения к общей БД (postgres из docker-compose). */
    protected static final String DB_URL =
            "jdbc:postgresql://localhost:" + env("DB_PORT", "5432") + "/" + env("DB_NAME", "smp_db");
    protected static final String DB_USER = env("DB_USER", "smp_user");
    protected static final String DB_PASSWORD = env("DB_PASSWORD", "smp_password");

    /** BIN, который Switch маршрутизирует на эмитента ISS001. */
    protected static final String BIN = "400000";

    /** Дневной/месячный лимит по умолчанию: заведомо больше любой суммы в сценарии. */
    protected static final long DEFAULT_DAILY_LIMIT = 1_000_000_000L;
    protected static final long DEFAULT_MONTHLY_LIMIT = 2_000_000_000L;

    /** Счётчик для генерации уникальных STAN и terminalId. */
    private static final AtomicInteger SEQ = new AtomicInteger(1);
    private static final AtomicInteger TERMINAL_SEQ = new AtomicInteger(1_000);

    /**
     * Создаёт карту через Gateway с балансом {@code initialBalance} и возвращает PAN.
     *
     * @param initialBalance начальный баланс в копейках
     * @return PAN созданной карты (16 цифр)
     */
    protected static String createCard(long initialBalance) {
        String cardholderName = "SCENARIO TEST " + randomUppercase(6);
        String body = "{"
                + "\"bin\":\"" + BIN + "\","
                + "\"cardholderName\":\"" + cardholderName + "\","
                + "\"currencyCode\":\"643\","
                + "\"dailyLimit\":" + DEFAULT_DAILY_LIMIT + ","
                + "\"monthlyLimit\":" + DEFAULT_MONTHLY_LIMIT + ","
                + "\"initialBalance\":" + initialBalance
                + "}";
        return postCard(body);
    }

    /**
     * Создаёт карту с переопределёнными лимитами (для сценария превышения лимита).
     *
     * @param initialBalance начальный баланс в копейках
     * @param dailyLimit     дневной лимит в копейках
     * @param monthlyLimit   месячный лимит в копейках
     * @return PAN созданной карты
     */
    protected static String createCard(long initialBalance, long dailyLimit, long monthlyLimit) {
        String cardholderName = "SCENARIO LIMIT " + randomUppercase(6);
        String body = "{"
                + "\"bin\":\"" + BIN + "\","
                + "\"cardholderName\":\"" + cardholderName + "\","
                + "\"currencyCode\":\"643\","
                + "\"dailyLimit\":" + dailyLimit + ","
                + "\"monthlyLimit\":" + monthlyLimit + ","
                + "\"initialBalance\":" + initialBalance
                + "}";
        return postCard(body);
    }

    private static String postCard(String body) {
        Response response = RestAssured
                .given()
                .baseUri(GATEWAY)
                .contentType("application/json")
                .body(body)
                .when()
                .post("/api/cards");

        String pan = response.jsonPath().getString("pan");
        if (pan == null || pan.length() != 16) {
            throw new IllegalStateException(
                    "Card creation failed. status=" + response.getStatusCode()
                            + " body=" + response.getBody().asString());
        }
        return pan;
    }

    /**
     * Отправляет авторизацию через Gateway (как реальный клиент).
     *
     * @param pan    номер карты
     * @param amount сумма в копейках
     * @return HTTP-ответ Gateway
     */
    protected static Response authorize(String pan, long amount) {
        String body = "{"
                + "\"mti\":\"0100\","
                + "\"stan\":\"" + uniqueStan() + "\","
                + "\"pan\":\"" + pan + "\","
                + "\"processingCode\":\"000000\","
                + "\"amount\":" + amount + ","
                + "\"currencyCode\":\"643\","
                + "\"transmissionDateTime\":\"2026-12-14T10:30:00Z\","
                + "\"terminalId\":\"" + uniqueTerminalId() + "\","
                + "\"merchantId\":\"MERCH0000000001\","
                + "\"mcc\":\"5411\","
                + "\"acquirerId\":\"ACQ001\""
                + "}";
        return RestAssured
                .given()
                .baseUri(GATEWAY)
                .contentType("application/json")
                .body(body)
                .when()
                .post("/api/transactions");
    }

    /** Генерирует уникальный 6-значный STAN (000001..999999). */
    protected static String uniqueStan() {
        return String.format("%06d", SEQ.getAndIncrement());
    }

    /** Генерирует уникальный terminalId (до 8 символов). */
    protected static String uniqueTerminalId() {
        return "TERM" + TERMINAL_SEQ.getAndIncrement();
    }

    /**
     * Собирает диагностическое сообщение по ответу авторизации: статус,
     * responseCode, declineReason и полное тело. Помогает при разборе падений
     * и для доказательств в баг-репортах.
     */
    protected static String responseDiagnostics(Response response) {
        return "status=" + response.jsonPath().getString("status")
                + " responseCode=" + response.jsonPath().getString("responseCode")
                + " declineReason=" + response.jsonPath().getString("declineReason")
                + " body=" + response.getBody().asString();
    }

    /**
     * Сравнивает два {@link BigDecimal} по числовому значению (compareTo),
     * игнорируя разницу масштаба (10000 vs 10000.00 считаются равными).
     */
    protected static void assertDecimalEquals(BigDecimal expected, BigDecimal actual, String message) {
        if (expected == null ? actual != null : expected.compareTo(actual) != 0) {
            fail(message + ": expected [" + expected + "] but found [" + actual + "]");
        }
    }

    // ---------------- Звено «данные»: чтение из общей БД ----------------

    /** Возвращает available_balance карты из таблицы cards (Card Management). */
    protected static BigDecimal readBalance(String pan) {
        return readBigDecimal("SELECT available_balance FROM cards WHERE pan = ?", pan);
    }

    /** Возвращает daily_limit карты из таблицы cards. */
    protected static BigDecimal readDailyLimit(String pan) {
        return readBigDecimal("SELECT daily_limit FROM cards WHERE pan = ?", pan);
    }

    /** Возвращает daily_amount из limit_usage за сегодня (или ZERO, если записи нет). */
    protected static BigDecimal readDailyLimitUsage(String pan) {
        return readUsage(pan, "daily_amount");
    }

    /** Возвращает monthly_amount из limit_usage за сегодня (или ZERO). */
    protected static BigDecimal readMonthlyLimitUsage(String pan) {
        return readUsage(pan, "monthly_amount");
    }

    private static BigDecimal readUsage(String pan, String column) {
        // Ищем самую свежую запись лимита по PAN. Authorization пишет usage_date
        // из transmissionDateTime запроса (в UTC), поэтому фиксированный
        // LocalDate.now() в часовом поясе хоста (напр. MSK) не совпадает с датой
        // записи. PAN в сценарии уникален, поэтому свежая запись — именно наша.
        String sql = "SELECT " + column + " FROM limit_usage WHERE pan = ? ORDER BY usage_date DESC LIMIT 1";
        try (Connection conn = connect();
             PreparedStatement st = conn.prepareStatement(sql)) {
            st.setString(1, pan);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(column) : BigDecimal.ZERO;
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read limit_usage for pan=" + pan, e);
        }
    }

    /** Количество записей reservations по PAN (Card Management). */
    protected static int countReservations(String pan) {
        return countRows("SELECT COUNT(*) FROM reservations WHERE pan = ?", pan);
    }

    /** Количество записей reservation_rollbacks по PAN (Card Management). */
    protected static int countRollbacks(String pan) {
        return countRows("SELECT COUNT(*) FROM reservation_rollbacks WHERE pan = ?", pan);
    }

    /** Количество транзакций по PAN в Transaction Logger. */
    protected static int countTransactions(String pan) {
        return countRows("SELECT COUNT(*) FROM transactions WHERE pan = ?", pan);
    }

    protected static int countRows(String sql, Object... params) {
        try (Connection conn = connect();
             PreparedStatement st = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                st.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = st.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot query DB: " + sql, e);
        }
    }

    protected static BigDecimal readBigDecimal(String sql, Object... params) {
        try (Connection conn = connect();
             PreparedStatement st = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                st.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO;
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read DB: " + sql, e);
        }
    }

    protected static Connection connect() throws SQLException {
        return DriverManager.getConnection(DB_URL, DB_USER, DB_PASSWORD);
    }

    /**
     * Генерирует строку из {@code length} случайных заглавных букв A–Z.
     * Card Management валидирует cardholderName: только заглавные буквы,
     * пробелы, апостроф, точка и дефис — цифры и строчные не допускаются.
     */
    private static String randomUppercase(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append((char) ('A' + (int) (Math.random() * 26)));
        }
        return sb.toString();
    }

    private static String env(String key, String def) {
        String v = System.getenv(key);
        return (v == null || v.isEmpty()) ? def : v;
    }
}
