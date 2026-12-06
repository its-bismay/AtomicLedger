package com.atomicledger;

import static com.atomicledger.LedgerModels.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY, noRollbackFor = LedgerException.class)
class LedgerService {
    private static final BigDecimal MAX_BALANCE = new BigDecimal("999999999999999.9999");
    private final LedgerRepository repository;
    private final FxService fx;
    private final JsonCodec json;

    LedgerService(LedgerRepository repository, FxService fx, JsonCodec json) {
        this.repository = repository;
        this.fx = fx;
        this.json = json;
    }

    public Receipt deposit(UUID walletId, BigDecimal amount, String key) {
        Wallet wallet = repository.lockWallet(walletId);
        BigDecimal normalized = money(amount);
        BigDecimal balance = creditBalance(wallet, normalized);
        Receipt receipt = new Receipt(UUID.randomUUID(), TransactionType.DEPOSIT, "COMPLETED",
                null, walletId, null, normalized, null);
        repository.updateBalance(walletId, balance);
        repository.insertTransaction(receipt, key);
        repository.appendEntry(receipt.transactionId(), walletId, EntryType.CREDIT, normalized, balance);
        repository.insertOutboxEvent(receipt, json.write(receipt));
        return receipt;
    }

    public Receipt transfer(TransferRequest request, String key) {
        UUID sourceId = request.sourceWalletId();
        UUID targetId = request.targetWalletId();
        int order = sourceId.toString().compareTo(targetId.toString());
        if (order == 0) {
            throw new InvalidRequestException("The source and target wallets must be different.");
        }
        Wallet first = repository.lockWallet(order < 0 ? sourceId : targetId);
        Wallet second = repository.lockWallet(order < 0 ? targetId : sourceId);
        Wallet source = order < 0 ? first : second;
        Wallet target = order < 0 ? second : first;

        BigDecimal debit = money(request.amount());
        if (source.balance().compareTo(debit) < 0) {
            throw new InsufficientFundsException();
        }

        boolean crossCurrency = source.currency() != target.currency();
        BigDecimal rate = null;
        if (crossCurrency || request.quoteId() != null) {
            rate = fx.rate(source.currency(), target.currency(), request.quoteId());
        }
        BigDecimal credit = crossCurrency ? money(debit.multiply(rate)) : debit;
        if (credit.signum() <= 0) {
            throw new InvalidRequestException("The converted amount is below 0.0001 in the target currency.");
        }
        BigDecimal sourceBalance = source.balance().subtract(debit);
        BigDecimal targetBalance = creditBalance(target, credit);
        TransactionType type = crossCurrency ? TransactionType.FX_TRANSFER : TransactionType.P2P_TRANSFER;
        Receipt receipt = new Receipt(UUID.randomUUID(), type, "COMPLETED", sourceId, targetId, debit, credit, rate);

        repository.updateBalance(sourceId, sourceBalance);
        repository.updateBalance(targetId, targetBalance);
        repository.insertTransaction(receipt, key);
        repository.appendEntry(receipt.transactionId(), sourceId, EntryType.DEBIT, debit, sourceBalance);
        repository.appendEntry(receipt.transactionId(), targetId, EntryType.CREDIT, credit, targetBalance);
        repository.insertOutboxEvent(receipt, json.write(receipt));
        return receipt;
    }

    private BigDecimal creditBalance(Wallet wallet, BigDecimal amount) {
        BigDecimal balance = wallet.balance().add(amount);
        if (balance.compareTo(MAX_BALANCE) > 0) {
            throw new InvalidRequestException("The credit exceeds the maximum wallet balance.");
        }
        return balance;
    }

    private BigDecimal money(BigDecimal value) {
        return value.setScale(4, RoundingMode.HALF_EVEN);
    }
}
