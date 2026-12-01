package com.govorun.lite.stats

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import java.util.concurrent.Executors

/** Numeric contributions from this installation. Historical dictation totals have their own journal. */
data class InputCounts(val voice: Long = 0, val keys: Long = 0, val swipes: Long = 0,
    val characters: Long = 0, val millimetres: Long = 0) {
    val words get() = voice + keys
    operator fun plus(other: InputCounts) = InputCounts(voice + other.voice, keys + other.keys,
        swipes + other.swipes, characters + other.characters, millimetres + other.millimetres)
}

data class InputHistory(val today: LocalDate = LocalDate.now(), val days: List<InputCounts> = List(7) { InputCounts() },
    val total: InputCounts = InputCounts()) {
    val week get() = days.fold(InputCounts(), InputCounts::plus)
}

internal class InputStatisticsStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "input-statistics.db", null, 1) {
    private val boot = android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
    init { setWriteAheadLoggingEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE reset_marker (id INTEGER PRIMARY KEY, boot INTEGER NOT NULL, elapsed INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE days (day TEXT PRIMARY KEY, voice INTEGER NOT NULL, keys INTEGER NOT NULL, " +
            "swipes INTEGER NOT NULL, characters INTEGER NOT NULL, millimetres INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unknown input statistics schema")

    fun add(day: String, counts: InputCounts, startedAt: Long) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val stale = db.rawQuery("SELECT elapsed FROM reset_marker WHERE id=1 AND boot=?", arrayOf(boot.toString())).use {
                it.moveToFirst() && startedAt <= it.getLong(0)
            }
            if (stale) return
            db.execSQL("INSERT OR IGNORE INTO days VALUES (?,0,0,0,0,0)", arrayOf(day))
            db.execSQL("UPDATE days SET voice=voice+?, keys=keys+?, swipes=swipes+?, characters=characters+?, " +
                "millimetres=millimetres+? WHERE day=?", arrayOf<Any>(counts.voice, counts.keys, counts.swipes,
                counts.characters, counts.millimetres, day))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun reset() {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.execSQL("INSERT OR REPLACE INTO reset_marker VALUES (1,?,?)", arrayOf<Any>(boot, android.os.SystemClock.elapsedRealtime()))
            db.execSQL("DELETE FROM days")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun history(today: LocalDate = LocalDate.now()): InputHistory {
        val days = MutableList(7) { InputCounts() }
        var total = InputCounts()
        // Both totals and visible days come from the same database snapshot.
        readableDatabase.rawQuery("SELECT day,voice,keys,swipes,characters,millimetres FROM days", null).use { cursor ->
            while (cursor.moveToNext()) {
                val item = InputCounts(cursor.getLong(1), cursor.getLong(2), cursor.getLong(3), cursor.getLong(4), cursor.getLong(5))
                total += item
                val index = 6L + LocalDate.parse(cursor.getString(0)).toEpochDay() - today.toEpochDay()
                if (index in 0..6) days[index.toInt()] = item
            }
        }
        return InputHistory(today, days, total)
    }
    companion object {
        const val ACTION_CHANGED = "com.govorun.lite.INPUT_STATISTICS_CHANGED"
        @Volatile private var instance: InputStatisticsStore? = null
        private val writer = Executors.newSingleThreadExecutor { work -> Thread(work, "input-statistics").apply { isDaemon = true } }
        fun get(context: Context): InputStatisticsStore = instance ?: synchronized(this) {
            instance ?: InputStatisticsStore(context.applicationContext).also { instance = it }
        }
        fun countableField(info: android.view.inputmethod.EditorInfo?): Boolean {
            if (info?.packageName.isNullOrBlank() || info == null ||
                info.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return false
            val type = info.inputType
            if (type and android.text.InputType.TYPE_MASK_CLASS != android.text.InputType.TYPE_CLASS_TEXT) return false
            return when (type and android.text.InputType.TYPE_MASK_VARIATION) {
                android.text.InputType.TYPE_TEXT_VARIATION_NORMAL, android.text.InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
                android.text.InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, android.text.InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> true
                else -> false
            }
        }
        fun enqueue(context: Context, day: String, counts: InputCounts, startedAt: Long = android.os.SystemClock.elapsedRealtime()) {
            val app = context.applicationContext
            writer.execute {
                try {
                    get(app).add(day, counts, startedAt)
                    app.sendBroadcast(android.content.Intent(ACTION_CHANGED).setPackage(app.packageName))
                } catch (_: android.database.SQLException) { /* Input delivery already succeeded. */ }
            }
        }
    }
}
