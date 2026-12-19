package dev.irohaco.core.database

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import androidx.annotation.WorkerThread
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

/**
 * Opens the app database (DATABASE_DESIGN §9, ADR-0005).
 *
 * Room entities cannot express CHECK constraints or triggers, so the database is never created from
 * the entities. On first launch it is built by running database/schema.sql (shipped as an asset)
 * and handed to Room as a pre-packaged database; Room then validates every entity against the real
 * tables (columns, types, NOT NULL, keys, foreign keys, indices) and fails to open on any mismatch.
 */
object IrohacoDatabaseFactory {
    const val NAME = "irohaco.db"
    private const val SCHEMA_ASSET = "schema.sql"

    /** [name] other than [NAME] lets tests keep their own file away from the app's open database. */
    @WorkerThread
    fun open(context: Context, name: String = NAME): IrohacoDatabase =
        open(context, context.assets.open(SCHEMA_ASSET).bufferedReader().use { it.readText() }, name)

    @WorkerThread
    internal fun open(context: Context, schemaSql: String, name: String): IrohacoDatabase {
        val builder = Room.databaseBuilder(context, IrohacoDatabase::class.java, name).addCallback(OnOpen)
        val path = context.getDatabasePath(name)
        if (path.exists()) SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use { widenChecks(it, schemaSql) }
        val bootstrap = if (path.exists()) null else createFromSchema(context, schemaSql, name)
        bootstrap?.let { builder.createFromFile(it) }
        val db = builder.build()
        try {
            db.openHelper.writableDatabase // copies and validates the bootstrap now, not on first query
        } catch (e: RuntimeException) {
            db.close()
            if (bootstrap != null) context.deleteDatabase(name) // a fresh copy holds no user data yet
            throw e
        } finally {
            bootstrap?.delete()
        }
        return db
    }

    private fun createFromSchema(context: Context, schemaSql: String, name: String): File {
        val file = File(context.cacheDir, "$name.bootstrap").apply { delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.beginTransaction()
            try {
                splitStatements(schemaSql).forEach { db.execSQL(it) }
                db.version = 1
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        return file
    }

    /**
     * Brings an existing database's CHECK lists up to schema.sql's, for the tables in [WIDENED]: SQLite cannot change a CHECK
     * in place, so the table is copied into a new one with the new CHECK and swapped in, all in one transaction. Rows are
     * copied as they are; a copy that does not hold every row is rolled back, leaving the old table untouched.
     */
    internal fun widenChecks(db: SQLiteDatabase, schemaSql: String) {
        val statements = splitStatements(schemaSql)
        for (table in WIDENED) {
            val wanted = statements.single { it.startsWith("CREATE TABLE $table (") }.removeSuffix(";")
            val current = db.rawQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table)).use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: continue
            if (CHECKS.findAll(current).map { it.value }.toList() == CHECKS.findAll(wanted).map { it.value }.toList()) continue
            db.execSQL("PRAGMA foreign_keys = OFF") // the tables that point at this one would block dropping it; the rows come straight back
            db.beginTransaction()
            try {
                val rows = DatabaseUtils.queryNumEntries(db, table)
                db.execSQL(wanted.replaceFirst("CREATE TABLE $table (", "CREATE TABLE ${table}_widened ("))
                db.execSQL("INSERT INTO ${table}_widened SELECT * FROM $table")
                db.execSQL("DROP TABLE $table")
                db.execSQL("ALTER TABLE ${table}_widened RENAME TO $table")
                // Dropping the old table took its indexes and triggers with it.
                statements.filter { Regex("^CREATE (UNIQUE INDEX|INDEX|TRIGGER) .*\\bON $table\\b").containsMatchIn(it) }.forEach(db::execSQL)
                check(DatabaseUtils.queryNumEntries(db, table) == rows) { "Widening $table lost rows" }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    /** Tables whose CHECK lists have grown since a database could have been made: the API formats and the tasks. */
    private val WIDENED = listOf("provider_connections", "egress_grants", "task_model_assignments")
    private val CHECKS = Regex("""CHECK\((?:[^()]|\([^()]*\))*\)""")

    // Foreign keys are off per connection unless asked for; ocr_fts and annotation_fts are derived, so they are made here (M2-07, M2-11).
    private object OnOpen : RoomDatabase.Callback() {
        override fun onOpen(db: SupportSQLiteDatabase) {
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL(RoomTextIndexStore.CREATE_FTS)
            db.execSQL(RoomAnnotationStore.CREATE_FTS)
        }
    }
}

/**
 * Splits schema.sql into single statements, because SQLiteDatabase.execSQL runs only one.
 * A trigger ends on a line that is exactly `END;` (or a one-line `BEGIN … END;`); a `CASE … END;`
 * line inside its body does not end it. Comment lines between statements are skipped.
 */
internal fun splitStatements(sql: String): List<String> {
    val statements = mutableListOf<String>()
    val current = StringBuilder()
    for (line in sql.lineSequence()) {
        val trimmed = line.trim()
        if (current.isEmpty() && (trimmed.isEmpty() || trimmed.startsWith("--"))) continue
        current.appendLine(line)
        if (!trimmed.endsWith(";")) continue
        val isTrigger = current.trimStart().startsWith("CREATE TRIGGER", ignoreCase = true)
        val endsTrigger = trimmed.equals("END;", ignoreCase = true) ||
            (trimmed.startsWith("BEGIN", ignoreCase = true) && trimmed.endsWith("END;", ignoreCase = true))
        if (!isTrigger || endsTrigger) {
            statements += current.toString().trim()
            current.clear()
        }
    }
    require(current.isBlank()) { "schema.sql ends inside a statement: ${current.lines().first()}" }
    return statements
}
