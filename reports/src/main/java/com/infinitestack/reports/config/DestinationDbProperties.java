package com.infinitestack.reports.config;

import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Destination database of the host (IS_DESTINATION_DB) and the credentials that go with it. The host
 * injects both sets (SPRING_DATASOURCE_* and ORACLE_DATASOURCE_*); only the one of the destination is
 * used, so an Oracle instance never falls back to the Postgres URL.
 */
@Component
public class DestinationDbProperties {

    private final String destination;
    private final String postgresUrl;
    private final String postgresUsername;
    private final String postgresPassword;
    private final String oracleUrl;
    private final String oracleUsername;
    private final String oraclePassword;

    public DestinationDbProperties(
            @Value("${infinitestack.destination.db:postgres}") String destination,
            @Value("${spring.datasource.url:}") String postgresUrl,
            @Value("${spring.datasource.username:}") String postgresUsername,
            @Value("${spring.datasource.password:}") String postgresPassword,
            @Value("${infinitestack.oracle.url:}") String oracleUrl,
            @Value("${infinitestack.oracle.username:}") String oracleUsername,
            @Value("${infinitestack.oracle.password:}") String oraclePassword) {
        String normalized = destination == null ? "" : destination.trim().toLowerCase(Locale.ROOT);
        if (!normalized.equals("postgres") && !normalized.equals("oracle")) {
            throw new IllegalStateException(
                    "Unsupported IS_DESTINATION_DB: '" + destination + "'. Use 'postgres' or 'oracle'.");
        }
        this.destination = normalized;
        this.postgresUrl = postgresUrl;
        this.postgresUsername = postgresUsername;
        this.postgresPassword = postgresPassword;
        this.oracleUrl = oracleUrl;
        this.oracleUsername = oracleUsername;
        this.oraclePassword = oraclePassword;
    }

    public boolean isOracle() {
        return destination.equals("oracle");
    }

    public String url() {
        String url = isOracle() ? oracleUrl : postgresUrl;
        if (url == null || url.isBlank()) {
            throw new IllegalStateException((isOracle() ? "ORACLE_DATASOURCE_URL" : "SPRING_DATASOURCE_URL")
                    + " is not set for IS_DESTINATION_DB=" + destination + ".");
        }
        return url;
    }

    public String username() {
        return isOracle() ? oracleUsername : postgresUsername;
    }

    public String password() {
        return isOracle() ? oraclePassword : postgresPassword;
    }

    /** The schema of the app tables on Oracle: the connecting user's own. */
    public String oracleSchema() {
        if (oracleUsername == null || oracleUsername.isBlank()) {
            throw new IllegalStateException("ORACLE_DATASOURCE_USERNAME is not set: it is the schema of the app tables.");
        }
        return oracleUsername.trim().toUpperCase(Locale.ROOT);
    }
}
