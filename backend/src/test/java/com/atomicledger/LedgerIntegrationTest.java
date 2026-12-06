package com.atomicledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class LedgerIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired StringRedisTemplate cache;

    @Test
    void concurrentDoubleSpendAllowsExactlyTenTransfers() throws Exception {
        UUID alice = wallet("alice", "USD");
        UUID bob = wallet("bob", "USD");
        assertThat(balance(alice)).isEqualByComparingTo("1000.0000");

        List<MvcResult> results = concurrent(30,
                index -> () -> transfer(UUID.randomUUID(), body(alice, bob, "100.0000")));
        assertThat(results.stream().filter(result -> status(result) == 201).count()).isEqualTo(10);
        var failures = results.stream().filter(result -> status(result) == 400).toList();
        assertThat(failures).hasSize(20);
        for (MvcResult failure : failures) {
            assertThat(response(failure).path("code").asText()).isEqualTo("INSUFFICIENT_FUNDS");
        }
        assertThat(balance(alice)).isEqualByComparingTo("0.0000");
        assertThat(balance(bob)).isEqualByComparingTo("2000.0000");
        assertThat(signedLedgerBalance(alice)).isEqualByComparingTo("0.0000");
        assertThat(signedLedgerBalance(bob)).isEqualByComparingTo("2000.0000");
        for (MvcResult success : results.stream().filter(result -> status(result) == 201).toList()) {
            UUID id = UUID.fromString(response(success).path("transactionId").asText());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE transaction_id = ?",
                    Long.class, id)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?",
                    Long.class, id)).isEqualTo(1L);
        }
    }

    @Test
    void bidirectionalTransfersCompleteAndConserveMoney() throws Exception {
        UUID alice = wallet("alice", "EUR");
        UUID bob = wallet("bob", "EUR");
        BigDecimal total = balance(alice).add(balance(bob));

        List<MvcResult> results = concurrent(40, index -> () -> {
            String payload = index < 20 ? body(alice, bob, "10.0000") : body(bob, alice, "10.0000");
            return transfer(UUID.randomUUID(), payload);
        });
        assertThat(results).hasSize(40).allSatisfy(result -> assertThat(status(result)).isEqualTo(201));
        assertThat(balance(alice).add(balance(bob))).isEqualByComparingTo(total);
        assertThat(balance(alice)).isEqualByComparingTo("1000.0000");
        assertThat(balance(bob)).isEqualByComparingTo("1000.0000");
    }

    @Test
    void idempotencyReplaysFromRedisAndPostgresAndRejectsChangedBody() throws Exception {
        UUID alice = wallet("alice", "GBP");
        UUID bob = wallet("bob", "GBP");
        BigDecimal before = balance(alice);
        UUID key = UUID.randomUUID();
        String payload = body(alice, bob, "75.2500");

        MvcResult original = transfer(key, payload);
        assertThat(status(original)).isEqualTo(201);
        assertThat(cache.hasKey("idemp:" + key)).isTrue();
        assertSameReceipt(original, transfer(key, payload));
        cache.delete("idemp:" + key);
        assertSameReceipt(original, transfer(key, payload));
        assertThat(balance(alice)).isEqualByComparingTo(before.subtract(new BigDecimal("75.2500")));

        MvcResult conflict = transfer(key, body(alice, bob, "75.2501"));
        assertThat(status(conflict)).isEqualTo(422);
        assertThat(response(conflict).path("code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(balance(alice)).isEqualByComparingTo(before.subtract(new BigDecimal("75.2500")));
    }

    @Test
    void concurrentReplayExecutesOneTransfer() throws Exception {
        UUID alice = wallet("alice", "INR");
        UUID bob = wallet("bob", "INR");
        BigDecimal before = balance(alice);
        UUID key = UUID.randomUUID();
        String payload = body(alice, bob, "25.0000");

        List<MvcResult> results = concurrent(12, index -> () -> transfer(key, payload));
        for (MvcResult result : results) {
            assertSameReceipt(results.getFirst(), result);
        }
        assertThat(balance(alice)).isEqualByComparingTo(before.subtract(new BigDecimal("25.0000")));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM transactions WHERE idempotency_key = ?",
                Long.class, key.toString())).isEqualTo(1L);
    }

    @Test
    void lockedQuoteIsAppliedAndADeletedQuoteIsRejected() throws Exception {
        UUID source = wallet("charlie", "USD");
        UUID target = wallet("charlie", "EUR");
        BigDecimal initial = balance(target);
        MvcResult response = mvc.perform(post("/api/v1/fx/quotes").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"sourceCurrency":"USD","targetCurrency":"EUR"}
                        """)).andReturn();
        assertThat(status(response)).isEqualTo(201);
        JsonNode quote = response(response);
        String quoteId = quote.path("quoteId").asText();
        assertThat(cache.getExpire("quote:" + quoteId, TimeUnit.MILLISECONDS)).isBetween(1L, 15000L);

        String payload = """
                {"sourceWalletId":"%s","targetWalletId":"%s","amount":"1.0000","quoteId":"%s"}
                """.formatted(source, target, quoteId);
        UUID key = UUID.randomUUID();
        MvcResult original = transfer(key, payload);
        assertThat(status(original)).isEqualTo(201);
        JsonNode receipt = response(original);
        assertThat(receipt.path("fxRate").asText()).isEqualTo(quote.path("rate").asText());
        assertThat(balance(target)).isEqualByComparingTo(initial.add(new BigDecimal(receipt.path("targetAmount").asText())));

        cache.delete("quote:" + quoteId);
        assertSameReceipt(original, transfer(key, payload));
        MvcResult expired = transfer(UUID.randomUUID(), payload);
        assertThat(status(expired)).isEqualTo(400);
        assertThat(response(expired).path("code").asText()).isEqualTo("EXPIRED_QUOTE");
    }

    @Test
    void depositReplaysAndKeyCannotBeReusedForAnotherWallet() throws Exception {
        UUID wallet = wallet("charlie", "GBP");
        UUID otherWallet = wallet("charlie", "INR");
        BigDecimal before = balance(wallet);
        UUID key = UUID.randomUUID();
        String payload = """
                {"amount":"500.0000"}
                """;
        MvcResult original = deposit(wallet, key, payload);
        assertSameReceipt(original, deposit(wallet, key, payload));
        assertThat(status(deposit(otherWallet, key, payload))).isEqualTo(422);
        assertThat(balance(wallet)).isEqualByComparingTo(before.add(new BigDecimal("500.0000")));
        assertThat(signedLedgerBalance(wallet)).isEqualByComparingTo(balance(wallet));
    }

    @Test
    void spotTransferRoundsCreditAndLeavesNoWritesForExcessInputPrecision() throws Exception {
        UUID source = wallet("charlie", "INR");
        UUID target = wallet("charlie", "GBP");
        BigDecimal initialSource = balance(source);
        BigDecimal initialTarget = balance(target);
        MvcResult invalid = transfer(UUID.randomUUID(), body(source, target, "10.00001"));
        assertThat(status(invalid)).isEqualTo(400);
        assertThat(balance(source)).isEqualByComparingTo(initialSource);
        assertThat(balance(target)).isEqualByComparingTo(initialTarget);

        MvcResult spot = transfer(UUID.randomUUID(), body(source, target, "10.0000"));
        assertThat(status(spot)).isEqualTo(201);
        JsonNode receipt = response(spot);
        BigDecimal rate = new BigDecimal(receipt.path("fxRate").asText());
        BigDecimal expectedCredit = rate.multiply(new BigDecimal("10.0000"))
                .setScale(4, RoundingMode.HALF_EVEN);
        assertThat(balance(source)).isEqualByComparingTo(initialSource.subtract(new BigDecimal("10.0000")));
        assertThat(balance(target)).isEqualByComparingTo(initialTarget.add(expectedCredit));
    }

    @Test
    void databaseRejectsLedgerMutations() {
        assertThatThrownBy(() -> jdbc.update("UPDATE ledger_entries SET amount = 0.0001"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM ledger_entries"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    }

    private List<MvcResult> concurrent(int count, IntFunction<Callable<MvcResult>> tasks) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(count);
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> futures = IntStream.range(0, count).mapToObj(index -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to start");
                }
                return tasks.apply(index).call();
            })).toList();
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
            var results = new ArrayList<MvcResult>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private UUID wallet(String username, String currency) {
        return jdbc.queryForObject("""
                SELECT w.id FROM wallets w JOIN users u ON u.id = w.user_id
                WHERE u.username = ? AND w.currency = ?
                """, UUID.class, username, currency);
    }

    private BigDecimal balance(UUID walletId) {
        return jdbc.queryForObject("SELECT balance FROM wallets WHERE id = ?", BigDecimal.class, walletId);
    }

    private BigDecimal signedLedgerBalance(UUID walletId) {
        return jdbc.queryForObject("""
                SELECT sum(CASE entry_type WHEN 'CREDIT' THEN amount ELSE -amount END)
                FROM ledger_entries WHERE wallet_id = ?
                """, BigDecimal.class, walletId);
    }

    private String body(UUID source, UUID target, String amount) {
        return """
                {"sourceWalletId":"%s","targetWalletId":"%s","amount":"%s"}
                """.formatted(source, target, amount);
    }

    private MvcResult deposit(UUID wallet, UUID key, String body) throws Exception {
        return mvc.perform(post("/api/v1/wallets/{walletId}/deposit", wallet).contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key.toString()).content(body)).andReturn();
    }

    private MvcResult transfer(UUID key, String body) throws Exception {
        return mvc.perform(post("/api/v1/transfers").contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key.toString()).content(body)).andReturn();
    }

    private JsonNode response(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    private void assertSameReceipt(MvcResult original, MvcResult replay) throws Exception {
        assertThat(status(original)).isEqualTo(201);
        assertThat(status(replay)).isEqualTo(201);
        assertThat(response(replay).path("transactionId")).isEqualTo(response(original).path("transactionId"));
        assertThat(replay.getResponse().getContentAsByteArray()).isEqualTo(original.getResponse().getContentAsByteArray());
    }
}
