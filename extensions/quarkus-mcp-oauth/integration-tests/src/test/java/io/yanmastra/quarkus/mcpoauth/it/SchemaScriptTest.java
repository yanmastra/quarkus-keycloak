package io.yanmastra.quarkus.mcpoauth.it;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Applications that use the script get the same tables as applications that let Hibernate create them. */
@QuarkusTest
class SchemaScriptTest {

    @Inject
    DataSource dataSource;

    @Test
    void theScriptAndTheEntitiesDescribeTheSameTables() throws Exception {
        String script;
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream("db/mcp-oauth.sql")) {
            script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("drop schema if exists from_script cascade; create schema from_script; set search_path to from_script");
            statement.execute(script);
            statement.execute("set search_path to public");

            for (String query : List.of(COLUMNS, INDEXES, CONSTRAINTS)) {
                TreeSet<String> entities = read(statement, query, "public");
                assertTrue(entities.size() >= 4, "the entities should have made tables: " + entities);
                assertEquals(String.join("\n", entities), String.join("\n", read(statement, query, "from_script")));
            }
        }
    }

    private static final String COLUMNS = """
            select table_name || '.' || column_name || ' ' || data_type || ' ' || coalesce(character_maximum_length, datetime_precision, 0) || ' ' || is_nullable
            from information_schema.columns where table_schema = '%s' and table_name like 'mcp\\_oauth\\_%%'""";
    private static final String INDEXES = """
            select replace(indexdef, schemaname || '.', '') from pg_indexes where schemaname = '%s' and tablename like 'mcp\\_oauth\\_%%'""";
    private static final String CONSTRAINTS = """
            select c.relname || ' ' || o.contype::text || ' ' || replace(pg_get_constraintdef(o.oid), n.nspname || '.', '')
            from pg_constraint o join pg_class c on c.oid = o.conrelid join pg_namespace n on n.oid = c.relnamespace
            where n.nspname = '%s' and c.relname like 'mcp\\_oauth\\_%%'""";

    private static TreeSet<String> read(Statement statement, String query, String schema) throws SQLException {
        TreeSet<String> rows = new TreeSet<>();
        try (ResultSet result = statement.executeQuery(query.formatted(schema))) {
            while (result.next()) rows.add(result.getString(1));
        }
        return rows;
    }
}
