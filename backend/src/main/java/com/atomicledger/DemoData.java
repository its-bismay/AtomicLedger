package com.atomicledger;

import static com.atomicledger.LedgerModels.Currency;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class DemoData implements CommandLineRunner {
    private final JdbcTemplate jdbc;
    private final LedgerService ledger;

    DemoData(JdbcTemplate jdbc, LedgerService ledger) {
        this.jdbc = jdbc;
        this.ledger = ledger;
    }

    @Override
    @Transactional
    public void run(String... args) {
        // Serialize seed startup across instances before checking for existing users.
        jdbc.execute("LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE");
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT FROM users)", Boolean.class))) {
            return;
        }
        for (String username : List.of("alice", "bob", "charlie")) {
            UUID userId = UUID.randomUUID();
            jdbc.update("INSERT INTO users (id, username, email) VALUES (?, ?, ?)",
                    userId, username, username + "@example.test");
            for (Currency currency : Currency.values()) {
                UUID walletId = UUID.randomUUID();
                jdbc.update("INSERT INTO wallets (id, user_id, currency) VALUES (?, ?, ?)",
                        walletId, userId, currency.name());
                ledger.deposit(walletId, new BigDecimal("1000.0000"), null);
            }
        }
    }
}
