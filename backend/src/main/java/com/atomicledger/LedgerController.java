package com.atomicledger;

import static com.atomicledger.LedgerModels.*;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class LedgerController {
    private final LedgerRepository repository;
    private final LedgerService ledger;
    private final IdempotencyService idempotency;
    private final FxService fx;
    private final JsonCodec json;
    private final Validator validator;

    LedgerController(LedgerRepository repository, LedgerService ledger, IdempotencyService idempotency,
                     FxService fx, JsonCodec json, Validator validator) {
        this.repository = repository;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.fx = fx;
        this.json = json;
        this.validator = validator;
    }

    @GetMapping("/users")
    List<User> users() {
        return repository.users();
    }

    @GetMapping("/wallets/{walletId}/ledger")
    List<LedgerEntry> ledger(@PathVariable UUID walletId) {
        return repository.ledger(walletId);
    }

    @GetMapping("/outbox")
    List<OutboxEvent> outbox() {
        return repository.recentOutbox();
    }

    @GetMapping("/fx/rates")
    FxService.Rates rates() {
        return fx.rates();
    }

    @PostMapping("/fx/quotes")
    @ResponseStatus(HttpStatus.CREATED)
    Quote quote(@Valid @RequestBody QuoteRequest request) {
        return fx.quote(request);
    }

    @PostMapping(value = "/wallets/{walletId}/deposit", consumes = MediaType.APPLICATION_JSON_VALUE)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
            content = @Content(schema = @Schema(implementation = DepositRequest.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Deposit completed",
            content = @Content(schema = @Schema(implementation = Receipt.class)))
    ResponseEntity<String> deposit(@PathVariable UUID walletId, @RequestHeader("Idempotency-Key") String key,
                                   @RequestBody byte[] body) {
        return idempotency.execute(key, "POST /api/v1/wallets/" + walletId + "/deposit", body,
                () -> ledger.deposit(walletId, validated(body, DepositRequest.class).amount(), key));
    }

    @PostMapping(value = "/transfers", consumes = MediaType.APPLICATION_JSON_VALUE)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
            content = @Content(schema = @Schema(implementation = TransferRequest.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Transfer completed",
            content = @Content(schema = @Schema(implementation = Receipt.class)))
    ResponseEntity<String> transfer(@RequestHeader("Idempotency-Key") String key, @RequestBody byte[] body) {
        return idempotency.execute(key, "POST /api/v1/transfers", body,
                () -> ledger.transfer(validated(body, TransferRequest.class), key));
    }

    private <T> T validated(byte[] body, Class<T> type) {
        T request = json.request(body, type);
        if (request == null) {
            throw new InvalidRequestException("The request body must be a JSON object.");
        }
        var violations = validator.validate(request);
        if (!violations.isEmpty()) {
            throw new InvalidRequestException(violations.stream()
                    .map(error -> error.getPropertyPath() + " " + error.getMessage())
                    .sorted().collect(Collectors.joining("; ")));
        }
        return request;
    }
}
