package com.infinitestack.reports.engine.block;

import java.util.Map;

/**
 * A functional unit of a report: receives typed inputs, produces typed outputs (ARCHITECTURE
 * section 10). Implementations are Spring beans, discovered by the {@link BlockRegistry}, so a new
 * Block does not change the engine.
 *
 * <p>A Block must not know the template, the PDF or other Blocks. Outputs not declared in the
 * definition are dropped by the engine.
 */
public interface ReportBlock {

    BlockDefinition definition();

    /** What the Flow editor shows about this Block; documentation, not contract. */
    default BlockDocs docs() {
        return BlockDocs.basic("Other");
    }

    /**
     * Whether this Block can run when the destination database is Oracle. False for a Block whose SQL
     * exists only for PostgreSQL/PostGIS: there it is listed with the reason and cannot be released.
     */
    default boolean supportsOracle() {
        return false;
    }

    /**
     * @param inputs already checked against the declared input types; optional ports may be absent
     * @return one entry per declared output
     */
    Map<String, Object> execute(Map<String, Object> inputs, ExecutionMetadata metadata) throws Exception;

    /**
     * Whether these outputs say that the data is still being prepared somewhere else. The execution
     * is then stored as WAITING, and the app runs this Block again, and the ones fed by it, until
     * the answer is false. Such a Block is called many times for one execution: it must only ask.
     */
    default boolean pending(Map<String, Object> outputs) {
        return false;
    }
}
