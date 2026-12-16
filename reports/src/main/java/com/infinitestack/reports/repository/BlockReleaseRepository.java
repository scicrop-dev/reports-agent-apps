package com.infinitestack.reports.repository;

import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.infinitestack.reports.catalog.BlockRelease;

/** Which Blocks an admin has released for use. */
@Repository
public class BlockReleaseRepository {

    private final JdbcTemplate jdbc;
    private final AppSchema schema;
    private final SchemaInitializer initializer;
    private final Json json;

    public BlockReleaseRepository(JdbcTemplate jdbc, AppSchema schema, SchemaInitializer initializer, Json json) {
        this.jdbc = jdbc;
        this.schema = schema;
        this.initializer = initializer;
        this.json = json;
    }

    private String table() { return schema.table(SchemaInitializer.T_BLOCK_RELEASE); }

    public Map<String, BlockRelease> findAll() {
        initializer.requireReady();
        return jdbc.query("SELECT * FROM " + table(), (rs, n) -> new BlockRelease(rs.getString("block_id"),
                        rs.getString("block_version"), rs.getString("released_by"), rs.getString("released_by_name"),
                        AppSchema.instant(rs, "released_at"), json.read(rs.getString("availability"), JsonNode.class)))
                .stream().collect(Collectors.toMap(BlockRelease::blockId, Function.identity()));
    }

    public Optional<BlockRelease> find(String blockId) {
        return Optional.ofNullable(findAll().get(blockId));
    }

    /** Releases the Block, or renews its release. */
    public void save(BlockRelease release) {
        initializer.requireReady();
        if (update(release)) return;
        try {
            jdbc.update("INSERT INTO " + table() + " (block_version, released_by, released_by_name, released_at, availability, block_id)"
                    + " VALUES (?, ?, ?, ?, " + schema.jsonParam() + ", ?)", values(release));
        } catch (DuplicateKeyException e) {
            // Another admin released it between the two statements.
            update(release);
        }
    }

    private boolean update(BlockRelease release) {
        return jdbc.update("UPDATE " + table() + " SET block_version = ?, released_by = ?, released_by_name = ?,"
                + " released_at = ?, availability = " + schema.jsonParam() + " WHERE block_id = ?", values(release)) > 0;
    }

    /** In the order of both statements: the key last. */
    private Object[] values(BlockRelease release) {
        return new Object[] {release.blockVersion(), release.releasedBy(), release.releasedByName(),
                AppSchema.at(release.releasedAt()), json.write(release.availability()), release.blockId()};
    }

    public boolean delete(String blockId) {
        initializer.requireReady();
        return jdbc.update("DELETE FROM " + table() + " WHERE block_id = ?", blockId) > 0;
    }
}
