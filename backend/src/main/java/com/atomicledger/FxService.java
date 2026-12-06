package com.atomicledger;

import static com.atomicledger.LedgerModels.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

@Service
class FxService {
    private static final Duration RATES_TTL = Duration.ofSeconds(30);
    private static final Duration QUOTE_TTL = Duration.ofSeconds(15);
    private static final String RATES_KEY = "fx:rates";
    private final RedisCache cache;
    private final JsonCodec json;
    private final Clock clock;

    FxService(RedisCache cache, JsonCodec json, Clock clock) {
        this.cache = cache;
        this.json = json;
        this.clock = clock;
    }

    Rates rates() {
        String cached = cache.getIfAvailable(RATES_KEY);
        if (cached != null) {
            return json.read(cached, Rates.class);
        }
        long bucket = clock.instant().getEpochSecond() / RATES_TTL.toSeconds();
        var snapshot = new Rates(Currency.USD, Map.of(
                Currency.USD, new BigDecimal("1.00000000"),
                Currency.EUR, jitter("0.92000000", bucket, 3),
                Currency.GBP, jitter("0.79000000", bucket, 5),
                Currency.INR, jitter("87.00000000", bucket, 7)));
        return json.read(cache.cacheSnapshot(RATES_KEY, json.write(snapshot), RATES_TTL), Rates.class);
    }

    Quote quote(QuoteRequest request) {
        if (request.sourceCurrency() == request.targetCurrency()) {
            throw new InvalidRequestException("Select two different currencies for an FX quote.");
        }
        BigDecimal rate = rate(request.sourceCurrency(), request.targetCurrency(), null);
        Quote quote = new Quote(UUID.randomUUID(), rate, clock.instant().plus(QUOTE_TTL));
        try {
            cache.put("quote:" + quote.quoteId(),
                    json.write(new LockedQuote(quote, request.sourceCurrency(), request.targetCurrency())), QUOTE_TTL);
        } catch (DataAccessException exception) {
            throw new FxUnavailableException();
        }
        return quote;
    }

    BigDecimal rate(Currency source, Currency target, UUID quoteId) {
        if (quoteId == null) {
            Rates snapshot = rates();
            return snapshot.rates().get(target).divide(snapshot.rates().get(source), 8, RoundingMode.HALF_EVEN);
        }

        String value;
        try {
            value = cache.get("quote:" + quoteId);
        } catch (DataAccessException exception) {
            throw new FxUnavailableException();
        }
        if (value == null) {
            throw new ExpiredQuoteException();
        }
        LockedQuote stored = json.read(value, LockedQuote.class);
        if (!clock.instant().isBefore(stored.quote().expiresAt())) {
            throw new ExpiredQuoteException();
        }
        if (stored.sourceCurrency() != source || stored.targetCurrency() != target) {
            throw new InvalidRequestException("The quote does not match the transfer currency pair.");
        }
        return stored.quote().rate();
    }

    private BigDecimal jitter(String base, long bucket, int multiplier) {
        long basisPoints = Math.floorMod(bucket * multiplier, 17) - 8;
        BigDecimal factor = BigDecimal.ONE.add(BigDecimal.valueOf(basisPoints, 4));
        return new BigDecimal(base).multiply(factor).setScale(8, RoundingMode.HALF_EVEN);
    }

    record Rates(Currency baseCurrency, Map<Currency, BigDecimal> rates) {}

    record LockedQuote(Quote quote, Currency sourceCurrency, Currency targetCurrency) {}
}
