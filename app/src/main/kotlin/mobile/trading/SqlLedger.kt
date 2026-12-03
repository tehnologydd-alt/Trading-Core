package mobile.trading

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import core.*

class SqlLedger(context: Context) : SQLiteOpenHelper(context.applicationContext, "trading.db", null, 1), ForecastLedger {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE forecast (id TEXT PRIMARY KEY NOT NULL, asset TEXT NOT NULL, tf INTEGER NOT NULL, setup TEXT NOT NULL, phase TEXT NOT NULL, side TEXT NOT NULL, version TEXT NOT NULL, created INTEGER NOT NULL, entry REAL NOT NULL, stop REAL NOT NULL, tp1 REAL NOT NULL, tp2 REAL NOT NULL, tp3 REAL NOT NULL, route TEXT NOT NULL)")
        db.execSQL("CREATE TABLE outcome (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL REFERENCES forecast(id), closed INTEGER NOT NULL, net_r REAL NOT NULL, mode TEXT NOT NULL)")
        db.execSQL("CREATE INDEX forecast_key ON forecast(asset,tf,setup,phase,side,version)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { error("Database migration required: $oldVersion -> $newVersion") }
    @Synchronized override fun <T> transaction(block: LedgerTransaction.() -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { val value = Tx(db).block(); db.setTransactionSuccessful(); return value }
        finally { db.endTransaction() }
    }
    private class Tx(private val db: SQLiteDatabase) : LedgerTransaction {
        private fun Cursor.s(name: String) = getString(getColumnIndexOrThrow(name))
        private fun Cursor.l(name: String) = getLong(getColumnIndexOrThrow(name))
        private fun Cursor.d(name: String) = getDouble(getColumnIndexOrThrow(name))
        private fun Cursor.readForecast(): StoredForecast {
            val key = SignalKey(s("asset"), l("tf"), Setup.valueOf(s("setup")), Phase.valueOf(s("phase")), Side.valueOf(s("side")), s("version"))
            return StoredForecast(Candidate(s("id"), key, l("created"), d("entry"), d("stop"), listOf(d("tp1"),d("tp2"),d("tp3"))), OutcomeMode.valueOf(s("route")))
        }
        private fun Cursor.readOutcome() = Outcome(s("id"), l("closed"), d("net_r"), OutcomeMode.valueOf(s("mode")))
        override fun forecast(id: String): StoredForecast? = db.rawQuery("SELECT * FROM forecast WHERE id=?", arrayOf(id)).use { if(it.moveToFirst()) it.readForecast() else null }
        override fun insertForecast(value: StoredForecast) {
            val c = value.candidate; val k = c.key
            require(c.targets.size == 3)
            val v = ContentValues().apply {
                put("id",c.id); put("asset",k.asset); put("tf",k.timeframeMs); put("setup",k.setup.name); put("phase",k.phase.name); put("side",k.side.name); put("version",k.version)
                put("created",c.time); put("entry",c.referencePrice); put("stop",c.invalidation); put("tp1",c.targets[0]); put("tp2",c.targets[1]); put("tp3",c.targets[2]); put("route",value.route.name)
            }
            db.insertOrThrow("forecast",null,v)
        }
        override fun outcome(id: String): Outcome? = db.rawQuery("SELECT * FROM outcome WHERE id=?",arrayOf(id)).use { if(it.moveToFirst()) it.readOutcome() else null }
        override fun insertOutcome(key: SignalKey,value: Outcome) {
            require(forecast(value.id)?.candidate?.key == key)
            db.insertOrThrow("outcome",null,ContentValues().apply { put("id",value.id); put("closed",value.time); put("net_r",value.netR); put("mode",value.mode.name) })
        }
        override fun outcomes(key: SignalKey): List<Outcome> = db.rawQuery("SELECT o.* FROM outcome o JOIN forecast f ON f.id=o.id WHERE f.asset=? AND f.tf=? AND f.setup=? AND f.phase=? AND f.side=? AND f.version=? ORDER BY o.seq",arrayOf(key.asset,key.timeframeMs.toString(),key.setup.name,key.phase.name,key.side.name,key.version)).use { c -> buildList { while(c.moveToNext()) add(c.readOutcome()) } }
        private fun count(sql: String): Int = db.rawQuery(sql,null).use { it.moveToFirst(); it.getInt(0) }
        override fun summary() = LedgerSummary(count("SELECT COUNT(*) FROM forecast WHERE route='WORKING'"),count("SELECT COUNT(*) FROM forecast WHERE route='SHADOW'"),count("SELECT COUNT(*) FROM outcome"))
    }
}
