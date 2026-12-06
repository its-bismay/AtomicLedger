# AtomicLedger

AtomicLedger is a local multi-currency ledger and instant P2P transfer engine. It includes a Java 21 and Spring Boot API, a React dashboard, and Docker Compose infrastructure for PostgreSQL 16 and Redis 7.

## Run locally

Prerequisites are JDK 21, Node.js 22.12 or newer, Docker with Compose v2, and `curl`. The Maven wrapper downloads Maven on its first run.

```bash
git clone https://github.com/its-bismay/AtomicLedger.git
cd AtomicLedger
docker compose up -d --wait
```

Start the API and dashboard in separate terminals from the project root.

```bash
cd backend
./mvnw spring-boot:run
```

```bash
cd frontend
npm ci
npm run dev
```

Open the [dashboard](http://localhost:5173), [Swagger UI](http://localhost:8080/swagger-ui.html), or [Actuator health](http://localhost:8080/actuator/health). The first startup seeds Alice, Bob, and Charlie with USD, EUR, GBP, and INR wallets, each funded with an opening credit of `1000.0000`.

Use `docker compose down` to stop the infrastructure. PostgreSQL keeps its data across restarts through the named volume. Connection settings can be overridden with `LEDGER_DB_URL`, `LEDGER_DB_USER`, `LEDGER_DB_PASSWORD`, `LEDGER_REDIS_HOST`, and `LEDGER_REDIS_PORT`.

This configuration is for local demos. The user switcher operates on demo accounts, the deposit endpoint credits simulated funds, and the webhook worker logs simulated dispatches. A deployment handling real funds requires authenticated users, wallet authorization, controlled funding, and a settlement model for FX.

## Try the demo

On a fresh database, open the dashboard as Alice and send `25.0000 USD` to Bob's USD wallet. Alice's USD balance becomes `975.0000` and Bob's becomes `1025.0000`. Select **Simulate Network Retry (Replay Same Key)** to get the same transaction ID. Both balances stay at their post-transfer values. In **Ledger Entries**, Alice's wallet shows a `DEBIT` and Bob's wallet shows a `CREDIT`. In **Outbox Events**, the transfer's simulated webhook switches to **Published** after the worker processes it.

For a cross-currency example, choose Alice's USD wallet and Bob's EUR wallet. Select **Lock FX Rate (15s)**, then send before the countdown expires. The EUR credit equals the USD amount multiplied by the locked rate, rounded to four decimal places.

## API examples

The following commands use `jq` to extract IDs. Run the final line of the transfer example again to replay the same key and body. Generate a fresh key for each new operation.

```bash
base=http://localhost:8080/api/v1
users=$(curl -fsS "$base/users")
alice_usd=$(jq -r '.[] | select(.username=="alice") | .wallets[] | select(.currency=="USD") | .id' <<< "$users")
bob_usd=$(jq -r '.[] | select(.username=="bob") | .wallets[] | select(.currency=="USD") | .id' <<< "$users")
bob_eur=$(jq -r '.[] | select(.username=="bob") | .wallets[] | select(.currency=="EUR") | .id' <<< "$users")

curl -fsS "$base/wallets/$alice_usd/deposit" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  --data '{"amount":"500.0000"}'

transfer_key=$(uuidgen)
transfer_body=$(jq -cn --arg source "$alice_usd" --arg target "$bob_usd" \
  '{sourceWalletId:$source,targetWalletId:$target,amount:"25.0000"}')
curl -fsS "$base/transfers" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $transfer_key" --data "$transfer_body"
```

Get a locked USD-to-EUR quote and send the request within 15 seconds. API clients may omit `quoteId` to use the current simulated spot rate. A provided quote must exist, be unexpired, and match the direction of the currency pair.

```bash
curl -fsS "$base/fx/rates"
quote=$(curl -fsS "$base/fx/quotes" -H 'Content-Type: application/json' \
  --data '{"sourceCurrency":"USD","targetCurrency":"EUR"}' | jq -r .quoteId)
fx_body=$(jq -cn --arg source "$alice_usd" --arg target "$bob_eur" --arg quote "$quote" \
  '{sourceWalletId:$source,targetWalletId:$target,amount:"5.0000",quoteId:$quote}')
curl -fsS "$base/transfers" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuidgen)" --data "$fx_body"

curl -fsS "$base/wallets/$alice_usd/ledger"
curl -fsS "$base/outbox"
```

Successful mutations return HTTP 201. Insufficient funds and expired quotes return 400. Unknown wallets return 404, and an idempotency key reused with a different request returns 422. Errors use `application/problem+json` and include a machine-readable code for domain errors.

## Verification

```bash
(cd backend && ./mvnw test)
(cd frontend && npm ci && npm run build)
```

Tests start their own PostgreSQL and Redis containers and need a running Docker daemon. They cover 30 competing debits, 40 simultaneous transfers in opposite directions, replay from Redis and PostgreSQL, a concurrent same-key race, quote handling, and database enforcement of ledger immutability.

The backend summary should report **8 tests, 0 failures, 0 errors, 0 skipped**.

| Scenario | Expected result |
| --- | --- |
| 30 concurrent $100 transfers from a wallet holding $1,000 | 10 complete, 20 fail for insufficient funds, and both the wallet balance and its signed ledger sum reach `0.0000`. |
| 40 simultaneous opposite-direction transfers | All 40 complete and the combined balance is conserved. |
| 12 concurrent requests using the same idempotency key | One transaction is recorded and every request returns the same transaction ID. |

## Architecture decision records

### ADR 1 — Decimal arithmetic

Java uses `BigDecimal` and PostgreSQL uses `NUMERIC(19,4)` for money and `NUMERIC(19,8)` for FX rates. Amounts are validated at the API boundary. FX division rounds to eight places with `HALF_EVEN`, then the converted credit rounds to four places. A converted amount that rounds to zero or would overflow the destination balance is rejected before any writes. Wallet balances and receipt amounts travel as decimal strings so JavaScript can display them without floating-point rounding.

### ADR 2 — Deterministic wallet locks

The JDBC repository uses explicit PostgreSQL `SELECT … FOR UPDATE` statements. Every transfer compares the canonical wallet UUID strings and locks the lower ID first. Opposite-direction transfers acquire the same locks in the same order. The funds check sees the locked source row, and a PostgreSQL check constraint independently enforces non-negative balances. Each balance update increments the wallet version. A database trigger rejects ledger updates, deletes, and truncation.

### ADR 3 — Durable idempotency

The SHA-256 fingerprint covers the HTTP operation, including the deposit wallet path, and the exact request body bytes. Redis caches committed responses for 24 hours. On a cache miss, a transaction-scoped PostgreSQL advisory lock serializes requests sharing a key before the durable record is checked. A successful receipt and financial changes commit together. Deterministic domain errors raised before any writes are also recorded for replay. Infrastructure errors roll back so the same key can retry. Dropping the Redis cache leaves the durable result available in PostgreSQL.

### ADR 4 — Transactional outbox

The wallet mutations, transaction row, ledger entries, and outbox event commit together. Every three seconds the worker claims up to 100 pending rows with `FOR UPDATE SKIP LOCKED`, logs each event, and updates its published flag. The event ID identifies the dispatch for deduplication if a worker retries after logging and before commit. The dashboard polls the recent outbox feed every three seconds while open.
