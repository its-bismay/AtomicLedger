package com.atomicledger;

import java.net.URI;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(LedgerException.class)
    ProblemDetail handleLedgerException(LedgerException exception) {
        return exception.problem();
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail handleValidation(MethodArgumentNotValidException exception) {
        String detail = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .sorted().collect(Collectors.joining("; "));
        return new InvalidRequestException(detail).problem();
    }
}

abstract class LedgerException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    LedgerException(HttpStatus status, String code, String detail) {
        super(detail);
        this.status = status;
        this.code = code;
    }

    ProblemDetail problem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, getMessage());
        problem.setType(URI.create("urn:atomic-ledger:" + code.toLowerCase(Locale.ROOT).replace('_', '-')));
        problem.setProperty("code", code);
        return problem;
    }
}

class InvalidRequestException extends LedgerException {
    InvalidRequestException(String detail) {
        super(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", detail);
    }
}

class InsufficientFundsException extends LedgerException {
    InsufficientFundsException() {
        super(HttpStatus.BAD_REQUEST, "INSUFFICIENT_FUNDS", "The source wallet has insufficient funds.");
    }
}

class ResourceNotFoundException extends LedgerException {
    ResourceNotFoundException(String detail) {
        super(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", detail);
    }
}

class IdempotencyConflictException extends LedgerException {
    IdempotencyConflictException() {
        super(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_CONFLICT",
                "This Idempotency-Key was already used for a different request.");
    }
}

class ExpiredQuoteException extends LedgerException {
    ExpiredQuoteException() {
        super(HttpStatus.BAD_REQUEST, "EXPIRED_QUOTE", "The FX quote is missing or expired.");
    }
}

class FxUnavailableException extends LedgerException {
    FxUnavailableException() {
        super(HttpStatus.SERVICE_UNAVAILABLE, "FX_UNAVAILABLE", "FX quotes are temporarily unavailable.");
    }
}
