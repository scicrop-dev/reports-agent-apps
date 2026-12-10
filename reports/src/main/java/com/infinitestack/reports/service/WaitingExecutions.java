package com.infinitestack.reports.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Looks, from time to time, for the executions with sections still being prepared. The state is in
 * the database, so an execution goes on waiting after the app restarts.
 */
@Configuration
@EnableScheduling
public class WaitingExecutions {

    private static final Logger log = LoggerFactory.getLogger(WaitingExecutions.class);

    private final ExecutionService executions;

    public WaitingExecutions(ExecutionService executions) {
        this.executions = executions;
    }

    @Scheduled(initialDelayString = "${reports.waiting.poll-ms:60000}", fixedDelayString = "${reports.waiting.poll-ms:60000}")
    void complete() {
        try {
            executions.completeWaiting();
        } catch (RuntimeException e) {
            log.warn("[REPORTS] waiting executions not checked: {}", e.getMessage());
        }
    }
}
