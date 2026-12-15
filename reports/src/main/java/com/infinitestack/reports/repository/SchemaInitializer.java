package com.infinitestack.reports.repository;

import java.sql.SQLException;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Creates the app's tables in the destination database the host injected.
 *
 * <p>Prepared in the background and never on the boot path: the host finishes the installation
 * when {@code /api/runtime-health} answers, so a slow customer database must not fail a good
 * package. {@link #ensureReady()} is retried by every repository call, so a database that comes
 * back later does not require reinstalling the plugin.
 */
@Component
public class SchemaInitializer {

    private static final Logger log = LoggerFactory.getLogger(SchemaInitializer.class);

    /** Bare names; the plugin_id prefix is the naming rule, the schema comes from config. */
    public static final String T_REPORT = "reports_report";
    public static final String T_REPORT_VERSION = "reports_report_version";
    public static final String T_EXECUTION = "reports_execution";
    public static final String T_EXECUTION_BLOCK = "reports_execution_block";
    public static final String T_BLOCK_RELEASE = "reports_block_release";

    /** PostgreSQL. Every statement takes the schema name as %1$s. */
    private static final List<String> DDL = List.of(
        // Reports are soft-deleted: their executions are an audit trail and must keep pointing somewhere.
        """
        CREATE TABLE IF NOT EXISTS %1$s.reports_report (
            id                BIGSERIAL    PRIMARY KEY,
            name              VARCHAR(200) NOT NULL,
            description       TEXT,
            owner_id          VARCHAR(120) NOT NULL,
            owner_name        VARCHAR(200),
            published_version INT,
            created_at        TIMESTAMPTZ  NOT NULL,
            updated_at        TIMESTAMPTZ  NOT NULL,
            deleted_at        TIMESTAMPTZ
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS %1$s.reports_report_version (
            report_id     BIGINT       NOT NULL REFERENCES %1$s.reports_report (id),
            version       INT          NOT NULL,
            status        VARCHAR(20)  NOT NULL,
            inputs_schema JSONB        NOT NULL,
            flow          JSONB        NOT NULL,
            template_html TEXT         NOT NULL,
            template_css  TEXT         NOT NULL,
            created_by    VARCHAR(120),
            created_at    TIMESTAMPTZ  NOT NULL,
            updated_at    TIMESTAMPTZ  NOT NULL,
            published_at  TIMESTAMPTZ,
            PRIMARY KEY (report_id, version)
        )
        """,
        // The context is kept so the result can be rendered again without running the Blocks again.
        """
        CREATE TABLE IF NOT EXISTS %1$s.reports_execution (
            id             BIGSERIAL    PRIMARY KEY,
            report_id      BIGINT       NOT NULL REFERENCES %1$s.reports_report (id),
            report_version INT          NOT NULL,
            status         VARCHAR(30)  NOT NULL,
            inputs         JSONB        NOT NULL,
            context        JSONB,
            block_versions JSONB,
            error          JSONB,
            started_by     VARCHAR(120),
            created_at     TIMESTAMPTZ  NOT NULL,
            finished_at    TIMESTAMPTZ,
            duration_ms    BIGINT
        )
        """,
        """
        CREATE INDEX IF NOT EXISTS idx_reports_execution_report_created
            ON %1$s.reports_execution (report_id, created_at DESC)
        """,
        """
        CREATE TABLE IF NOT EXISTS %1$s.reports_execution_block (
            execution_id  BIGINT       NOT NULL REFERENCES %1$s.reports_execution (id) ON DELETE CASCADE,
            position      INT          NOT NULL,
            node_id       VARCHAR(100) NOT NULL,
            block_id      VARCHAR(100) NOT NULL,
            block_version VARCHAR(40)  NOT NULL,
            status        VARCHAR(20)  NOT NULL,
            inputs        JSONB,
            outputs       JSONB,
            error         TEXT,
            started_at    TIMESTAMPTZ  NOT NULL,
            finished_at   TIMESTAMPTZ  NOT NULL,
            duration_ms   BIGINT       NOT NULL,
            PRIMARY KEY (execution_id, position)
        )
        """,
        // Phase 5: paper settings of the PDF. ALTER so an existing install gains the column.
        """
        ALTER TABLE %1$s.reports_report_version ADD COLUMN IF NOT EXISTS page_settings JSONB
        """,
        // Phase 7: a re-run points to the execution it reproduces.
        """
        ALTER TABLE %1$s.reports_execution ADD COLUMN IF NOT EXISTS rerun_of BIGINT
        """,
        // The executions whose pending sections the app still has to complete.
        """
        CREATE INDEX IF NOT EXISTS idx_reports_execution_waiting
            ON %1$s.reports_execution (created_at) WHERE status = 'WAITING'
        """,
        // A report copied from a ready-made report remembers which one, and its version at the copy.
        """
        ALTER TABLE %1$s.reports_report ADD COLUMN IF NOT EXISTS ready_made_id VARCHAR(100)
        """,
        """
        ALTER TABLE %1$s.reports_report ADD COLUMN IF NOT EXISTS ready_made_version VARCHAR(40)
        """,
        // One row per released Block. availability is the catalog diagnosis at the moment of release.
        """
        CREATE TABLE IF NOT EXISTS %1$s.reports_block_release (
            block_id         VARCHAR(100) PRIMARY KEY,
            block_version    VARCHAR(40)  NOT NULL,
            released_by      VARCHAR(120) NOT NULL,
            released_by_name VARCHAR(200),
            released_at      TIMESTAMPTZ  NOT NULL,
            availability     JSONB
        )
        """
    );

    /**
     * Oracle, which starts from the complete layout. %1$s is the prefix of every table (schema and app
     * prefix). Texts that may be empty are nullable, because Oracle stores '' as NULL. Before 23ai it has
     * no IF NOT EXISTS: each statement runs as is and only an "already exists" error is ignored.
     */
    private static final List<String> ORACLE_DDL = List.of(
        """
        CREATE TABLE %1$sREPORTS_REPORT (
            id                 NUMBER(19)          GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
            name               VARCHAR2(200 CHAR)  NOT NULL,
            description        CLOB,
            owner_id           VARCHAR2(120 CHAR)  NOT NULL,
            owner_name         VARCHAR2(200 CHAR),
            published_version  NUMBER(10),
            created_at         TIMESTAMP WITH TIME ZONE NOT NULL,
            updated_at         TIMESTAMP WITH TIME ZONE NOT NULL,
            deleted_at         TIMESTAMP WITH TIME ZONE,
            ready_made_id      VARCHAR2(100 CHAR),
            ready_made_version VARCHAR2(40 CHAR)
        )
        """,
        """
        CREATE TABLE %1$sREPORTS_REPORT_VERSION (
            report_id     NUMBER(19)         NOT NULL REFERENCES %1$sREPORTS_REPORT (id),
            version       NUMBER(10)         NOT NULL,
            status        VARCHAR2(20 CHAR)  NOT NULL,
            inputs_schema CLOB               NOT NULL,
            flow          CLOB               NOT NULL,
            template_html CLOB,
            template_css  CLOB,
            page_settings CLOB,
            created_by    VARCHAR2(120 CHAR),
            created_at    TIMESTAMP WITH TIME ZONE NOT NULL,
            updated_at    TIMESTAMP WITH TIME ZONE NOT NULL,
            published_at  TIMESTAMP WITH TIME ZONE,
            PRIMARY KEY (report_id, version)
        )
        """,
        """
        CREATE TABLE %1$sREPORTS_EXECUTION (
            id             NUMBER(19)         GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
            report_id      NUMBER(19)         NOT NULL REFERENCES %1$sREPORTS_REPORT (id),
            report_version NUMBER(10)         NOT NULL,
            status         VARCHAR2(30 CHAR)  NOT NULL,
            inputs         CLOB               NOT NULL,
            context        CLOB,
            block_versions CLOB,
            error          CLOB,
            started_by     VARCHAR2(120 CHAR),
            created_at     TIMESTAMP WITH TIME ZONE NOT NULL,
            finished_at    TIMESTAMP WITH TIME ZONE,
            duration_ms    NUMBER(19),
            rerun_of       NUMBER(19)
        )
        """,
        "CREATE INDEX %1$sREPORTS_EXEC_REPORT_IDX ON %1$sREPORTS_EXECUTION (report_id, created_at)",
        "CREATE INDEX %1$sREPORTS_EXEC_STATUS_IDX ON %1$sREPORTS_EXECUTION (status, created_at)",
        """
        CREATE TABLE %1$sREPORTS_EXECUTION_BLOCK (
            execution_id  NUMBER(19)         NOT NULL REFERENCES %1$sREPORTS_EXECUTION (id) ON DELETE CASCADE,
            position      NUMBER(10)         NOT NULL,
            node_id       VARCHAR2(100 CHAR) NOT NULL,
            block_id      VARCHAR2(100 CHAR) NOT NULL,
            block_version VARCHAR2(40 CHAR)  NOT NULL,
            status        VARCHAR2(20 CHAR)  NOT NULL,
            inputs        CLOB,
            outputs       CLOB,
            error         CLOB,
            started_at    TIMESTAMP WITH TIME ZONE NOT NULL,
            finished_at   TIMESTAMP WITH TIME ZONE NOT NULL,
            duration_ms   NUMBER(19)         NOT NULL,
            PRIMARY KEY (execution_id, position)
        )
        """,
        """
        CREATE TABLE %1$sREPORTS_BLOCK_RELEASE (
            block_id         VARCHAR2(100 CHAR) PRIMARY KEY,
            block_version    VARCHAR2(40 CHAR)  NOT NULL,
            released_by      VARCHAR2(120 CHAR) NOT NULL,
            released_by_name VARCHAR2(200 CHAR),
            released_at      TIMESTAMP WITH TIME ZONE NOT NULL,
            availability     CLOB
        )
        """
    );

    /** ORA-00955 name already used, ORA-01408 columns already indexed. */
    private static final Set<Integer> ORACLE_ALREADY_EXISTS = Set.of(955, 1408);

    private final JdbcTemplate jdbc;
    private final AppSchema appSchema;
    private volatile boolean ready = false;
    private volatile String lastError = null;

    public SchemaInitializer(JdbcTemplate jdbc, AppSchema appSchema) {
        this.jdbc = jdbc;
        this.appSchema = appSchema;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void prepareInBackground() {
        Thread thread = new Thread(this::ensureReady, "reports-schema-init");
        thread.setDaemon(true);
        thread.start();
    }

    /** @return true when the tables exist. Never throws: the reason stays in {@link #lastError()}. */
    public boolean ensureReady() {
        if (ready) return true;
        synchronized (this) {
            if (ready) return true;
            try {
                if (appSchema.isOracle()) createOnOracle();
                else createOnPostgres();
                ready = true;
                lastError = null;
                log.info("[reports] schema ready ({}: {}, {}, {}, {}, {})", appSchema.name(),
                        T_REPORT, T_REPORT_VERSION, T_EXECUTION, T_EXECUTION_BLOCK, T_BLOCK_RELEASE);
                return true;
            } catch (Exception e) {
                lastError = e.getMessage();
                log.warn("[reports] could not prepare the schema: {}", e.getMessage());
                return false;
            }
        }
    }

    private void createOnPostgres() {
        // The schema first: every following statement is qualified, so it has to exist.
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS " + appSchema.name());
        for (String ddl : DDL) jdbc.execute(ddl.formatted(appSchema.name()));
    }

    private void createOnOracle() {
        for (String ddl : ORACLE_DDL) {
            try {
                jdbc.execute(ddl.formatted(appSchema.table("")).trim());
            } catch (DataAccessException e) {
                if (!alreadyExists(e)) throw e;
            }
        }
    }

    /** Oracle's SQLException has a cause of its own, without the code: look at the exception itself, not at the root. */
    private static boolean alreadyExists(DataAccessException e) {
        return e.getCause() instanceof SQLException sql && ORACLE_ALREADY_EXISTS.contains(sql.getErrorCode());
    }

    /** Called by repositories before touching the tables. */
    public void requireReady() {
        if (!ensureReady()) {
            throw new IllegalStateException("The database is not ready: " + lastError);
        }
    }

    public String lastError() {
        return lastError;
    }
}
