package io.github.helloadityadev.richyrich.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File

/**
 * The project's "generate schema" Gradle task body (run via JavaExec from
 * `generateSchemaSnapshot` in build.gradle.kts).
 *
 * SQLDelight 2.4.1's `verifyMigrations` compares the CURRENT `.sq` catalog
 * against a committed schema snapshot (`<version>.db`) plus the `.sqm`
 * chain — but the plugin registers no task to produce that snapshot. This
 * tool writes it using SQLDelight's OWN generated `Schema` object, so the
 * baseline is exactly the schema SQLDelight derives from the sources:
 *
 *   core/database/src/main/sqldelight/<version>.db   (committed)
 *
 * Future schema changes: bump the schema by adding `.sqm` migrations, then
 * run this task again to emit the new `<version>.db` alongside them.
 */
object GenerateSchemaSnapshot {
    fun generate(targetDir: File) {
        val version = RichyRichDatabase.Schema.version
        val target = File(targetDir, "$version.db")
        if (target.exists()) {
            target.delete()
        }
        val driver = JdbcSqliteDriver("jdbc:sqlite:${target.absolutePath}")
        try {
            RichyRichDatabase.Schema.create(driver)
        } finally {
            driver.close()
        }
        check(target.exists() && target.length() > 0) { "snapshot was not written: $target" }
        println("wrote ${target.absolutePath} (schema version $version)")
    }
}

fun main(args: Array<String>) {
    require(args.size == 1) { "usage: GenerateSchemaSnapshot <sqldelight-source-dir>" }
    GenerateSchemaSnapshot.generate(File(args[0]))
}
