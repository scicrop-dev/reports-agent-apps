package com.infinitestack.reports.execution;

/** Execution lifecycle (ARCHITECTURE sections 23-24). GENERATING_OUTPUT arrives with the PDF (Phase 5).
 * WAITING: the result can already be read, and the sections still being prepared elsewhere complete by themselves. */
public enum ExecutionStatus {
    CREATED, VALIDATING, RUNNING, RENDERING, GENERATING_OUTPUT, WAITING, COMPLETED, FAILED, CANCELLED
}
