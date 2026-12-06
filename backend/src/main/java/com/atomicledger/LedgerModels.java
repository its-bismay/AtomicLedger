package com.atomicledger;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class LedgerModels {
    private LedgerModels() {}

    public enum Currency { USD, EUR, GBP, INR }

    public enum TransactionType { DEPOSIT, P2P_TRANSFER, FX_TRANSFER }

    public enum EntryType { DEBIT, CREDIT }

    public record Wallet(UUID id, Currency currency, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal balance) {}

    public record User(UUID id, String username, String email, List<Wallet> wallets) {}

    public record DepositRequest(
            @NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal amount) {}

    public record TransferRequest(
            @NotNull UUID sourceWalletId,
            @NotNull UUID targetWalletId,
            @NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal amount,
            UUID quoteId) {}

    public record QuoteRequest(@NotNull Currency sourceCurrency, @NotNull Currency targetCurrency) {}

    public record Quote(UUID quoteId, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal rate, Instant expiresAt) {}

    public record Receipt(UUID transactionId, TransactionType type, String status,
                          UUID sourceWalletId, UUID targetWalletId,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal sourceAmount,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal targetAmount,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal fxRate) {}

    public record LedgerEntry(UUID id, UUID transactionId, UUID walletId, EntryType entryType,
                              @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                              @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal balanceAfter, Instant createdAt) {}

    public record OutboxEvent(UUID id, String aggregateType, UUID aggregateId, String eventType,
                              String payload, boolean published, Instant createdAt) {}
}
