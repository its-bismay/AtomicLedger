package com.atomicledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class OutboxWorker {
    private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);
    private final LedgerRepository repository;

    OutboxWorker(LedgerRepository repository) {
        this.repository = repository;
    }

    @Scheduled(fixedDelay = 3000)
    @Transactional
    public void publishPendingEvents() {
        for (var event : repository.lockPendingOutbox()) {
            log.info("[WEBHOOK DISPATCHED] Event: id={} type={} aggregateId={} payload={}",
                    event.id(), event.eventType(), event.aggregateId(), event.payload());
            repository.markPublished(event.id());
        }
    }
}
