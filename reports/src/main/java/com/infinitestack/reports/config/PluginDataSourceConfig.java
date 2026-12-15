package com.infinitestack.reports.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import com.zaxxer.hikari.HikariDataSource;

/** The two pools of the app, on the destination database of the host (see {@link DestinationDbProperties}). */
@Configuration
public class PluginDataSourceConfig {

    /**
     * Small Hikari pool on the host datasource. Configured here, before the pool exists, and not by
     * binding spring.datasource.hikari.*: in the IS the pool is already started when that binding
     * runs, and Hikari refuses changes to a started pool ("The configuration of the pool is sealed
     * once started"), so the app would fail to boot.
     */
    @Bean
    @Primary
    public HikariDataSource dataSource(DestinationDbProperties db) {
        HikariDataSource dataSource = pool("reports", db.url(), db.username(), db.password());
        dataSource.setMaximumPoolSize(5);
        return dataSource;
    }

    /**
     * Read-only pool used by Blocks to read catalog data (gold tables). In the IS it points to the
     * same host database as the main pool; it exists so that a Block can never write, whatever SQL
     * it runs, and so that its load is capped separately. For local development it can point to
     * another database of the same kind (reports.block-datasource.*), e.g. a dev database with real
     * data while the app's own tables live in a local Postgres.
     */
    @Bean(name = "blockDataSource")
    public HikariDataSource blockDataSource(DestinationDbProperties db,
            @Value("${reports.block-datasource.url:}") String url,
            @Value("${reports.block-datasource.username:}") String username,
            @Value("${reports.block-datasource.password:}") String password) {
        HikariDataSource dataSource = url.isBlank()
                ? pool("reports-blocks", db.url(), db.username(), db.password())
                : pool("reports-blocks", url, username.isBlank() ? db.username() : username,
                        password.isBlank() ? db.password() : password);
        dataSource.setReadOnly(true);
        dataSource.setMaximumPoolSize(3);
        return dataSource;
    }

    /** Opens no connection until the first query: the app must answer the health check without a database. */
    private static HikariDataSource pool(String name, String url, String username, String password) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setPoolName(name);
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setMinimumIdle(0);
        dataSource.setInitializationFailTimeout(-1);
        return dataSource;
    }
}
