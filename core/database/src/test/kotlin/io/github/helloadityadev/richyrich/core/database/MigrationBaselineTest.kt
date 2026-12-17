package io.github.helloadityadev.richyrich.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Backlog task 1.6 migration verification:
 * - the committed baseline snapshot (`src/main/sqldelight/<version>.db`)
 *   corresponds EXACTLY to the schema the current `.sq` sources generate —
 *   the same comparison `verifyMainRichyRichDatabaseMigration` makes in CI;
 * - fresh database creation from the Schema object is deterministic.
 *
 * Forward migrations are exercised by the SQLDelight verify task itself
 * (`.sqm` chain replayed over the committed snapshot) — new schema
 * versions must ship a `.sqm` plus a regenerated snapshot
 * (`:core:database:generateSchemaSnapshot`).
 */
class MigrationBaselineTest {
    @Test fun committedSnapshotMatchesCurrentSchema() {
        // the schema SQLDelight derives from the current .sq sources…
        val freshFile = File.createTempFile("rr-fresh-schema", ".db")
        val fresh = JdbcSqliteDriver("jdbc:sqlite:${freshFile.absolutePath}")
        RichyRichDatabase.Schema.create(fresh)
        fresh.close()

        // …and the committed baseline the verify task replays migrations on
        val committedFile =
            File(
                System.getProperty("rr.schema.baseline")
                    ?: error("rr.schema.baseline system property not set"),
            )
        try {
            assertEquals(
                sqliteCatalog(freshFile),
                sqliteCatalog(committedFile),
                "the committed <version>.db baseline drifted from the current .sq sources — " +
                    "regenerate it with :core:database:generateSchemaSnapshot and commit the result",
            )
        } finally {
            freshFile.delete()
        }
    }

    @Test fun schemaVersionIsOne() {
        // v0.2 is schema version 1; the first forward migration becomes 2.sqm
        assertEquals(1L, RichyRichDatabase.Schema.version)
    }

    /** The authoritative catalog: every object SQLite knows, DDL included. */
    private fun sqliteCatalog(db: File): List<String> {
        DriverManager.getConnection("jdbc:sqlite:${db.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT type, name, sql FROM sqlite_master " +
                            "WHERE name NOT LIKE 'sqlite_%' ORDER BY type, name",
                    ).use { resultSet ->
                        val rows = mutableListOf<String>()
                        while (resultSet.next()) {
                            rows += "${resultSet.getString(1)}|${resultSet.getString(2)}|${resultSet.getString(3)}"
                        }
                        return rows
                    }
            }
        }
    }
}
