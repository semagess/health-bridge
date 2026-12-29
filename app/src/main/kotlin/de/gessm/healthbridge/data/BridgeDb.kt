package de.gessm.healthbridge.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import de.gessm.healthbridge.core.Automation
import de.gessm.healthbridge.core.AppState
import de.gessm.healthbridge.core.Entry
import de.gessm.healthbridge.core.EntryState
import de.gessm.healthbridge.core.EntryStore
import de.gessm.healthbridge.core.Feed
import de.gessm.healthbridge.core.FeedItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class WatchappRow(val uuid: String, val name: String?, val state: AppState, val entries: Int) {
    val isAutomation get() = Automation.isAutomation(uuid)
}

/** Outbox between the watch and Health Connect. Data stays here until it has been written. */
class BridgeDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "bridge.db", null, 3), EntryStore {

    private val _changes = MutableStateFlow(0)

    /** Emits a new value after every change, so the UI can reload. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE apps (uuid TEXT PRIMARY KEY, name TEXT, state TEXT NOT NULL)")
        db.execSQL(
            """CREATE TABLE entries (
                id TEXT PRIMARY KEY, app TEXT NOT NULL, type INTEGER NOT NULL,
                subtract INTEGER NOT NULL, automatic INTEGER NOT NULL,
                end_sec INTEGER NOT NULL, duration_sec INTEGER NOT NULL,
                value1 INTEGER NOT NULL, value2 INTEGER NOT NULL,
                version INTEGER NOT NULL, written INTEGER NOT NULL,
                state TEXT NOT NULL, error TEXT)""",
        )
        db.execSQL("CREATE INDEX entries_state ON entries (state)")
        db.execSQL("CREATE INDEX entries_time ON entries (app, type, end_sec)")
        createKeys(db)
        createFeed(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createKeys(db)
        if (oldVersion < 3) createFeed(db)
    }

    /**
     * Version 3: accepted entries as they arrived, for watchapps that want to receive entries of
     * other sources. The list id changes when the list starts over, so watches start over too.
     */
    private fun createFeed(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE feed (
                number INTEGER PRIMARY KEY AUTOINCREMENT, app TEXT NOT NULL, type INTEGER NOT NULL,
                subtract INTEGER NOT NULL, automatic INTEGER NOT NULL, end_sec INTEGER NOT NULL,
                duration_sec INTEGER NOT NULL, value1 INTEGER NOT NULL, value2 INTEGER NOT NULL)""",
        )
        db.execSQL("CREATE TABLE subscriptions (app TEXT PRIMARY KEY, types TEXT NOT NULL, delivered INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            "INSERT INTO meta VALUES ('list', ?)",
            arrayOf(java.security.SecureRandom().nextInt().toString()),
        )
    }

    /** Version 2: one secret key per automation. */
    private fun createKeys(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE keys (key TEXT PRIMARY KEY, app TEXT NOT NULL)")
    }

    override fun <T> transaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        val result = try {
            block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
        notifyChanged()
        return result
    }

    private fun notifyChanged() = _changes.update { it + 1 }

    // --- Watchapps ---------------------------------------------------------------------------

    override fun touchApp(uuid: String): AppState {
        val values = ContentValues().apply {
            put("uuid", uuid)
            put("state", AppState.WAITING.name)
        }
        writableDatabase.insertWithOnConflict("apps", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        return readableDatabase.rawQuery("SELECT state FROM apps WHERE uuid = ?", arrayOf(uuid)).use {
            it.moveToFirst()
            AppState.valueOf(it.getString(0))
        }
    }

    fun appName(uuid: String): String? =
        readableDatabase.rawQuery("SELECT name FROM apps WHERE uuid = ?", arrayOf(uuid)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun setAppName(uuid: String, name: String) {
        writableDatabase.execSQL("UPDATE apps SET name = ? WHERE uuid = ?", arrayOf(name, uuid))
        notifyChanged()
    }

    fun setAppState(uuid: String, state: AppState) {
        transaction {
            writableDatabase.execSQL("UPDATE apps SET state = ? WHERE uuid = ?", arrayOf(state.name, uuid))
            if (state == AppState.BLOCKED) {
                // Never written and no longer wanted.
                writableDatabase.execSQL(
                    "DELETE FROM entries WHERE app = ? AND written = 0 AND state = ?",
                    arrayOf(uuid, EntryState.PENDING_WRITE.name),
                )
            }
        }
    }

    // --- Automations --------------------------------------------------------------------------

    /** Creates an allowed automation source and returns its key. */
    fun createAutomation(name: String): String = transaction {
        val uuid = Automation.SOURCE_PREFIX + randomText(6)
        val key = randomText(18)
        writableDatabase.insertOrThrow("apps", null, ContentValues().apply {
            put("uuid", uuid)
            put("name", name)
            put("state", AppState.ALLOWED.name)
        })
        writableDatabase.insertOrThrow("keys", null, ContentValues().apply {
            put("key", key)
            put("app", uuid)
        })
        key
    }

    fun keyFor(uuid: String): String? =
        readableDatabase.rawQuery("SELECT key FROM keys WHERE app = ?", arrayOf(uuid)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun sourceForKey(key: String): String? = if (key.isEmpty()) {
        null
    } else {
        readableDatabase.rawQuery("SELECT app FROM keys WHERE key = ?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }

    private fun randomText(bytes: Int): String {
        val raw = ByteArray(bytes).also { java.security.SecureRandom().nextBytes(it) }
        return Base64.encodeToString(raw, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    fun apps(): List<WatchappRow> = readableDatabase.rawQuery(
        """SELECT a.uuid, a.name, a.state, (SELECT COUNT(*) FROM entries e WHERE e.app = a.uuid)
           FROM apps a ORDER BY a.state = 'WAITING' DESC, a.name""",
        null,
    ).use { c ->
        c.mapAll { WatchappRow(getString(0), getString(1), AppState.valueOf(getString(2)), getInt(3)) }
    }

    // --- Entries -----------------------------------------------------------------------------

    override fun insertIfNew(entry: Entry): Boolean {
        val isNew = writableDatabase.insertWithOnConflict(
            "entries", null, entry.toValues(), SQLiteDatabase.CONFLICT_IGNORE,
        ) != -1L
        if (isNew && entry.error == null) {
            writableDatabase.insert(
                "feed", null,
                ContentValues().apply {
                    put("app", entry.appUuid)
                    put("type", entry.typeCode)
                    put("subtract", if (entry.subtract) 1 else 0)
                    put("automatic", if (entry.automatic) 1 else 0)
                    put("end_sec", entry.endSec)
                    put("duration_sec", entry.durationSec)
                    put("value1", entry.value1)
                    put("value2", entry.value2)
                },
            )
        }
        return isNew
    }

    // --- Passing entries on to watchapps -----------------------------------------------------

    val listId: Int
        get() = readableDatabase.rawQuery("SELECT value FROM meta WHERE key = 'list'", null).use {
            it.moveToFirst()
            it.getString(0).toInt()
        }

    /** Keeps what was delivered before, so a watchapp that opens again only gets what is new. */
    fun subscribe(app: String, types: Set<Int>) {
        // No upsert: Android 9 has SQLite 3.22.
        val list = types.sorted().joinToString(",")
        transaction {
            writableDatabase.execSQL("INSERT OR IGNORE INTO subscriptions VALUES (?, ?, 0)", arrayOf(app, list))
            writableDatabase.execSQL("UPDATE subscriptions SET types = ? WHERE app = ?", arrayOf(list, app))
        }
    }

    fun acknowledge(app: String, ack: Feed.Ack) {
        if (ack.list != listId) return
        writableDatabase.execSQL(
            "UPDATE subscriptions SET delivered = MAX(delivered, ?) WHERE app = ?",
            arrayOf<Any>(ack.number, app),
        )
    }

    /** Allowed watchapps that want entries. */
    fun subscribers(): List<String> = readableDatabase.rawQuery(
        "SELECT s.app FROM subscriptions s JOIN apps a ON a.uuid = s.app WHERE a.state = 'ALLOWED'",
        null,
    ).use { c -> c.mapAll { getString(0) } }

    /**
     * The next entries for [app]: from allowed sources other than [app] itself, of the wanted
     * types and not older than [Feed.MAX_AGE_SEC]. Empty if [app] is not allowed.
     */
    fun undelivered(app: String, nowSec: Long, limit: Int = Feed.BATCH): List<FeedItem> {
        val types = readableDatabase.rawQuery(
            """SELECT s.types, s.delivered FROM subscriptions s JOIN apps a ON a.uuid = s.app
               WHERE s.app = ? AND a.state = 'ALLOWED'""",
            arrayOf(app),
        ).use { if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null } ?: return emptyList()
        val (typeList, delivered) = types
        if (typeList.isEmpty()) return emptyList()
        return readableDatabase.rawQuery(
            """SELECT f.* FROM feed f JOIN apps a ON a.uuid = f.app
               WHERE f.number > ? AND f.app != ? AND a.state = 'ALLOWED' AND f.type IN ($typeList)
               AND f.end_sec >= ? ORDER BY f.number LIMIT $limit""",
            arrayOf(delivered.toString(), app, (nowSec - Feed.MAX_AGE_SEC).toString()),
        ).use { c ->
            c.mapAll {
                fun col(name: String) = getColumnIndexOrThrow(name)
                FeedItem(
                    number = getLong(col("number")),
                    source = getString(col("app")),
                    typeCode = getInt(col("type")),
                    subtract = getInt(col("subtract")) != 0,
                    automatic = getInt(col("automatic")) != 0,
                    endSec = getLong(col("end_sec")),
                    durationSec = getLong(col("duration_sec")),
                    value1 = getInt(col("value1")),
                    value2 = getInt(col("value2")),
                )
            }
        }
    }

    /** The list only needs to cover what a watchapp could still use. */
    fun trimFeed(nowSec: Long) {
        writableDatabase.execSQL(
            "DELETE FROM feed WHERE end_sec < ?",
            arrayOf<Any>(nowSec - Feed.MAX_AGE_SEC - 24 * 3600),
        )
    }

    override fun update(entry: Entry) {
        writableDatabase.update("entries", entry.toValues(), "id = ?", arrayOf(entry.id))
    }

    override fun additions(appUuid: String, typeCode: Int, fromSec: Long, toSec: Long): List<Entry> =
        query(
            """SELECT * FROM entries WHERE app = ? AND type = ? AND end_sec >= ? AND end_sec < ?
               AND subtract = 0 AND value1 > 0 AND state IN ('PENDING_WRITE', 'SYNCED')
               ORDER BY end_sec DESC, rowid DESC""",
            appUuid, typeCode.toString(), fromSec.toString(), toSec.toString(),
        )

    /** Entries of allowed apps that wait for Health Connect. */
    fun pending(state: EntryState, typeCodes: Collection<Int>, limit: Int): List<Entry> =
        if (typeCodes.isEmpty()) {
            emptyList()
        } else {
            query(
                """SELECT e.* FROM entries e JOIN apps a ON a.uuid = e.app
                   WHERE e.state = ? AND a.state = 'ALLOWED' AND e.type IN (${typeCodes.joinToString()})
                   ORDER BY e.end_sec LIMIT $limit""",
                state.name,
            )
        }

    /** The version check keeps a correction that arrived while the older version was being written. */
    fun markWritten(entries: List<Entry>) = transaction {
        for (e in entries) {
            writableDatabase.execSQL("UPDATE entries SET written = 1 WHERE id = ?", arrayOf(e.id))
            writableDatabase.execSQL(
                "UPDATE entries SET state = ? WHERE id = ? AND version = ? AND state = ?",
                arrayOf<Any>(EntryState.SYNCED.name, e.id, e.version, EntryState.PENDING_WRITE.name),
            )
            // Reduced to zero while it was being written: it has to be deleted now.
            writableDatabase.execSQL(
                "UPDATE entries SET state = ? WHERE id = ? AND state = ?",
                arrayOf(EntryState.PENDING_DELETE.name, e.id, EntryState.DONE.name),
            )
        }
    }

    fun markDeleted(entries: List<Entry>) = transaction {
        for (e in entries) update(e.copy(state = EntryState.DONE, written = false))
    }

    fun markFailed(entry: Entry, error: String) = transaction {
        update(entry.copy(state = EntryState.FAILED, error = error))
    }

    fun recent(limit: Int): List<Entry> =
        query("SELECT * FROM entries ORDER BY end_sec DESC, rowid DESC LIMIT $limit")

    fun sum(typeCode: Int, fromSec: Long): Long = readableDatabase.rawQuery(
        """SELECT COALESCE(SUM(e.value1), 0) FROM entries e JOIN apps a ON a.uuid = e.app
           WHERE e.type = ? AND e.end_sec >= ? AND e.subtract = 0 AND e.state != 'FAILED' AND a.state != 'BLOCKED'""",
        arrayOf(typeCode.toString(), fromSec.toString()),
    ).use {
        it.moveToFirst()
        it.getLong(0)
    }

    /** Types that watchapps have sent. Only these need a Health Connect permission. */
    fun usedTypeCodes(): Set<Int> =
        readableDatabase.rawQuery(
            """SELECT DISTINCT e.type FROM entries e JOIN apps a ON a.uuid = e.app
               WHERE e.state != 'FAILED' AND a.state != 'BLOCKED'""",
            null,
        ).use { c -> c.mapAll { getInt(0) }.toSet() }

    private fun query(sql: String, vararg args: String): List<Entry> =
        readableDatabase.rawQuery(sql, args).use { c ->
            c.mapAll {
                fun col(name: String) = getColumnIndexOrThrow(name)
                Entry(
                    id = getString(col("id")),
                    appUuid = getString(col("app")),
                    typeCode = getInt(col("type")),
                    subtract = getInt(col("subtract")) != 0,
                    automatic = getInt(col("automatic")) != 0,
                    endSec = getLong(col("end_sec")),
                    durationSec = getLong(col("duration_sec")),
                    value1 = getInt(col("value1")),
                    value2 = getInt(col("value2")),
                    version = getLong(col("version")),
                    written = getInt(col("written")) != 0,
                    state = EntryState.valueOf(getString(col("state"))),
                    error = getString(col("error")),
                )
            }
        }

    private fun Entry.toValues() = ContentValues().apply {
        put("id", id)
        put("app", appUuid)
        put("type", typeCode)
        put("subtract", if (subtract) 1 else 0)
        put("automatic", if (automatic) 1 else 0)
        put("end_sec", endSec)
        put("duration_sec", durationSec)
        put("value1", value1)
        put("value2", value2)
        put("version", version)
        put("written", if (written) 1 else 0)
        put("state", state.name)
        put("error", error)
    }

    private fun <T> Cursor.mapAll(mapper: Cursor.() -> T): List<T> = buildList {
        while (moveToNext()) add(mapper())
    }

    companion object {
        @Volatile
        private var instance: BridgeDb? = null

        fun get(context: Context): BridgeDb =
            instance ?: synchronized(this) { instance ?: BridgeDb(context).also { instance = it } }
    }
}
