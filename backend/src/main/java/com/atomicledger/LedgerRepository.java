package com.atomicledger;

import static com.atomicledger.LedgerModels.*;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class LedgerRepository {
    private final JdbcTemplate jdbc;

    LedgerRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Wallet lockWallet(UUID id) {
        return jdbc.query("SELECT id, currency, balance FROM wallets WHERE id = ? FOR UPDATE",
                (row, index) -> wallet(row), id).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Wallet " + id + " was not found."));
    }

    void updateBalance(UUID id, BigDecimal balance) {
        jdbc.update("UPDATE wallets SET balance = ?, version = version + 1 WHERE id = ?", balance, id);
    }

    void insertTransaction(Receipt receipt, String key) {
        jdbc.update("""
                INSERT INTO transactions (id, idempotency_key, type, status, source_wallet_id,
                    target_wallet_id, source_amount, target_amount, fx_rate)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, receipt.transactionId(), key, receipt.type().name(), receipt.status(), receipt.sourceWalletId(),
                receipt.targetWalletId(), receipt.sourceAmount(), receipt.targetAmount(), receipt.fxRate());
    }

    void appendEntry(UUID transaction, UUID wallet, EntryType type, BigDecimal amount, BigDecimal balance) {
        jdbc.update("""
                INSERT INTO ledger_entries (id, transaction_id, wallet_id, entry_type, amount, balance_after)
                VALUES (?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), transaction, wallet, type.name(), amount, balance);
    }

    void insertOutboxEvent(Receipt receipt, String payload) {
        jdbc.update("""
                INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload)
                VALUES (?, 'TRANSACTION', ?, ?, ?)
                """, UUID.randomUUID(), receipt.transactionId(), receipt.type().name() + "_COMPLETED", payload);
    }

    List<User> users() {
        return jdbc.query("""
                SELECT u.id AS user_id, u.username, u.email, w.id, w.currency, w.balance
                FROM users u LEFT JOIN wallets w ON u.id = w.user_id
                ORDER BY u.username, w.currency
                """, rows -> {
            var users = new LinkedHashMap<UUID, User>();
            while (rows.next()) {
                UUID userId = rows.getObject("user_id", UUID.class);
                if (!users.containsKey(userId)) {
                    users.put(userId, new User(userId, rows.getString("username"), rows.getString("email"),
                            new ArrayList<>()));
                }
                if (rows.getObject("id") != null) {
                    users.get(userId).wallets().add(wallet(rows));
                }
            }
            return List.copyOf(users.values());
        });
    }

    List<LedgerEntry> ledger(UUID id) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT FROM wallets WHERE id = ?)",
                Boolean.class, id))) {
            throw new ResourceNotFoundException("Wallet " + id + " was not found.");
        }
        return jdbc.query("""
                SELECT * FROM ledger_entries WHERE wallet_id = ? ORDER BY created_at DESC, id DESC
                """, (row, index) -> new LedgerEntry(row.getObject("id", UUID.class),
                row.getObject("transaction_id", UUID.class), row.getObject("wallet_id", UUID.class),
                EntryType.valueOf(row.getString("entry_type")), row.getBigDecimal("amount"),
                row.getBigDecimal("balance_after"), row.getTimestamp("created_at").toInstant()), id);
    }

    List<OutboxEvent> recentOutbox() {
        return jdbc.query("SELECT * FROM outbox_events ORDER BY created_at DESC, id DESC LIMIT 100",
                (row, index) -> outboxEvent(row));
    }

    List<OutboxEvent> lockPendingOutbox() {
        return jdbc.query("""
                SELECT * FROM outbox_events WHERE NOT published
                ORDER BY created_at, id LIMIT 100 FOR UPDATE SKIP LOCKED
                """, (row, index) -> outboxEvent(row));
    }

    void markPublished(UUID id) {
        jdbc.update("UPDATE outbox_events SET published = TRUE WHERE id = ?", id);
    }

    private Wallet wallet(ResultSet row) throws SQLException {
        return new Wallet(row.getObject("id", UUID.class), Currency.valueOf(row.getString("currency")),
                row.getBigDecimal("balance"));
    }

    private OutboxEvent outboxEvent(ResultSet row) throws SQLException {
        return new OutboxEvent(row.getObject("id", UUID.class), row.getString("aggregate_type"),
                row.getObject("aggregate_id", UUID.class), row.getString("event_type"),
                row.getString("payload"), row.getBoolean("published"), row.getTimestamp("created_at").toInstant());
    }
}
