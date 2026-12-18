package com.processing.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.processing.authorization.Application;
import com.processing.cardmanagement.models.Card;
import com.processing.cardmanagement.models.CardStatus;
import com.processing.cardmanagement.repositories.CardRepository;
import com.processing.common.dto.authorization.AuthorizationRequest;
import com.processing.common.dto.authorization.AuthorizationResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Сквозной проход транзакции по цепочке сервисов (практика 6, задание 3).
 * <p>
 * В одном JVM поднимаются PostgreSQL и RabbitMQ в контейнерах Testcontainers,
 * а также четыре сервиса как отдельные Spring-контексты: Switch, Authorization,
 * Card Management и Transaction Logger. Unmanaged-зависимости (BIN-lookup,
 * Merchant Acquirer) заменяются заглушками WireMock. Сценарий: подготовка карты,
 * POST /api/internal/route в Switch, синхронный ответ APPROVED и проверка следов
 * внутри сервисов — запись в БД Transaction Logger (через брокер), изменение
 * лимита в БД Authorization и резерв в БД Card Management.
 */
@Testcontainers
class TransactionChainIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static RabbitMQContainer rabbitMq = new RabbitMQContainer("rabbitmq:3.13-management")
        .withAdminUser("smp")
        .withAdminPassword("smp");

    private static WireMockServer wireMock;

    private static ConfigurableApplicationContext cmsCtx;
    private static ConfigurableApplicationContext loggerCtx;
    private static ConfigurableApplicationContext authCtx;
    private static ConfigurableApplicationContext switchCtx;

    private static int cmsPort;
    private static int authPort;
    private static int switchPort;

    private static final AtomicLong STAN_SEQ = new AtomicLong(1);
    private static final AtomicLong PAN_SEQ = new AtomicLong(1_000_000);

    @BeforeAll
    static void startStack() {
        wireMock = new WireMockServer(new WireMockConfiguration().dynamicPort());
        wireMock.start();
        wireMock.stubFor(get(urlMatching("/api/bin/.*"))
            .willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"issuerId\":\"ISS001\"}")));
        wireMock.stubFor(post(urlEqualTo("/api/simulator/merchant/fee"))
            .willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"acquirerFee\":100}")));
        String wireMockUrl = "http://localhost:" + wireMock.port();

        String jdbcUrl = postgres.getJdbcUrl();
        String user = postgres.getUsername();
        String password = postgres.getPassword();
        String rabbitHost = rabbitMq.getHost();
        int rabbitPort = rabbitMq.getAmqpPort();

        createRrnSequence(jdbcUrl, user, password);

        cmsCtx = app(com.processing.cardmanagement.Application.class, "cms-it",
            dbProps(jdbcUrl, user, password, rabbitHost, rabbitPort));
        cmsPort = port(cmsCtx);

        loggerCtx = app(com.processing.transactionlogger.Application.class, "logger-it",
            dbProps(jdbcUrl, user, password, rabbitHost, rabbitPort));
        // logger port не нужен напрямую — Switch пишет в него через RabbitMQ.

        authCtx = app(Application.class, "auth-it",
            "spring.datasource.url=" + jdbcUrl,
            "spring.datasource.username=" + user,
            "spring.datasource.password=" + password,
            "card-management.url=http://localhost:" + cmsPort,
            "bin-lookup.url=" + wireMockUrl);
        authPort = port(authCtx);

        switchCtx = app(SwitchItApplication.class, "switch-it",
            "switch.authorization-url=http://localhost:" + authPort,
            "switch.logger-url=http://localhost:" + 1,
            "switch.merchant-acquirer-url=" + wireMockUrl,
            "spring.rabbitmq.host=" + rabbitHost,
            "spring.rabbitmq.port=" + rabbitPort);
        switchPort = port(switchCtx);
    }

    @AfterAll
    static void stopStack() {
        close(switchCtx);
        close(authCtx);
        close(loggerCtx);
        close(cmsCtx);
        if (wireMock != null) {
            wireMock.stop();
        }
    }

    @Test
    void transactionFlowsThroughTheWholeChain() {
        String pan = uniquePan();
        seedCard(pan);

        AuthorizationRequest request = AuthorizationRequest.builder()
            .mti("0100")
            .stan(uniqueStan())
            .pan(pan)
            .processingCode("000000")
            .amount(new BigDecimal("15000"))
            .currencyCode("643")
            .transmissionDateTime(Instant.now())
            .terminalId("TERM0001")
            .terminalType("POS")
            .merchantId("MERCH0000000001")
            .mcc("5045")
            .acquirerId("ACQ001")
            .issuerId("ISS001")
            .build();

        AuthorizationResponse response = route(request);

        assertThat(response.status()).isEqualTo(AuthorizationResponse.STATUS_APPROVED);
        String rrn = response.rrn();
        assertThat(rrn).isNotBlank();

        // След в БД Card Management: резерв создан.
        assertThat(countRows("SELECT COUNT(*) FROM reservations WHERE pan = ? AND rrn = ?", pan, rrn))
            .isEqualTo(1);

        // След в БД Authorization: лимит по карте увеличился на сумму транзакции.
        BigDecimal dailyAmount = readDailyAmount(pan);
        assertThat(dailyAmount).isEqualByComparingTo("15000");

        // Асинхронный след в БД Transaction Logger (через брокер): запись с тем же RRN.
        await().atMost(10, TimeUnit.SECONDS)
            .pollInterval(200, TimeUnit.MILLISECONDS)
            .untilAsserted(() ->
                assertThat(countRows("SELECT COUNT(*) FROM transactions WHERE rrn = ?", rrn))
                    .isEqualTo(1));
    }

    private AuthorizationResponse route(AuthorizationRequest request) {
        RestClient restClient = RestClient.create();
        return restClient.post()
            .uri("http://localhost:" + switchPort + "/api/internal/route")
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .body(request)
            .retrieve()
            .body(AuthorizationResponse.class);
    }

    private void seedCard(String pan) {
        CardRepository cardRepository = cmsCtx.getBean(CardRepository.class);
        cardRepository.create(new Card(
            UUID.randomUUID(),
            pan,
            "400000",
            "IVAN IVANOV",
            YearMonth.now().plusYears(3),
            CardStatus.ACTIVE,
            "643",
            new BigDecimal("15000000"),
            new BigDecimal("300000000"),
            new BigDecimal("10000000"),
            "ISS001"
        ));
    }

    private BigDecimal readDailyAmount(String pan) {
        try (Connection conn = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             PreparedStatement st = conn.prepareStatement(
                 "SELECT daily_amount FROM limit_usage WHERE pan = ?")) {
            st.setString(1, pan);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getBigDecimal("daily_amount") : BigDecimal.ZERO;
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read limit_usage", e);
        }
    }

    private int countRows(String sql, Object... params) {
        try (Connection conn = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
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

    private static void createRrnSequence(String jdbcUrl, String user, String password) {
        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, password);
             PreparedStatement st = conn.prepareStatement(
                 "CREATE SEQUENCE IF NOT EXISTS rrn_seq "
                 + "INCREMENT BY 1 START WITH 0 MINVALUE 0 MAXVALUE 99999 CYCLE")) {
            st.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot create rrn_seq", e);
        }
    }

    private static ConfigurableApplicationContext app(Class<?> appClass, String configName,
                                                      String... props) {
        // Динамические значения (адреса контейнеров, сервисов) передаются как аргументы
        // командной строки: у них наивысший приоритет, поэтому они перекрывают значения
        // из конфиг-файлов {configName}.yaml/.properties (иначе заглушки localhost:1
        // перекрывали бы реальные адреса контейнеров Testcontainers).
        String[] args = new String[props.length + 5];
        args[0] = "--spring.config.name=" + configName;
        args[1] = "--server.port=0";
        args[2] = "--spring.main.banner-mode=off";
        args[3] = "--logging.level.root=WARN";
        args[4] = "--logging.level.com.processing=INFO";
        for (int i = 0; i < props.length; i++) {
            args[i + 5] = "--" + props[i];
        }
        return new SpringApplicationBuilder(appClass)
            .web(WebApplicationType.SERVLET)
            .run(args);
    }

    private static String[] dbProps(String jdbcUrl, String user, String password,
                                    String rabbitHost, int rabbitPort) {
        return new String[] {
            "spring.datasource.url=" + jdbcUrl,
            "spring.datasource.username=" + user,
            "spring.datasource.password=" + password,
            "spring.rabbitmq.host=" + rabbitHost,
            "spring.rabbitmq.port=" + rabbitPort,
            "spring.rabbitmq.username=smp",
            "spring.rabbitmq.password=smp",
            "spring.rabbitmq.virtual-host=/"
        };
    }

    private static int port(ConfigurableApplicationContext ctx) {
        return ctx.getEnvironment().getProperty("local.server.port", Integer.class);
    }

    private static void close(ConfigurableApplicationContext ctx) {
        if (ctx != null) {
            ctx.close();
        }
    }

    private static String uniquePan() {
        return "400000" + String.format("%010d", PAN_SEQ.getAndIncrement());
    }

    private static String uniqueStan() {
        return String.format("%06d", STAN_SEQ.getAndIncrement());
    }
}
