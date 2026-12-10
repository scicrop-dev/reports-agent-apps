package com.infinitestack.reports.engine.block;

/**
 * What a Block may know about the execution it runs in. It deliberately carries no other Block's
 * values and nothing about the template: a Block only sees its own inputs (ARCHITECTURE section 10).
 *
 * @param lastAttempt the execution will not wait any longer: a Block that can be pending
 *                    ({@link ReportBlock#pending}) must give a final answer
 */
public record ExecutionMetadata(Long executionId, long reportId, int reportVersion, String userId, String userRole,
                                boolean lastAttempt) {

    public ExecutionMetadata(Long executionId, long reportId, int reportVersion, String userId, String userRole) {
        this(executionId, reportId, reportVersion, userId, userRole, false);
    }
}
