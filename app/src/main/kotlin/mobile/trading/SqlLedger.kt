package mobile.trading

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import core.*

class SqlLedger(context: Context) : SQLiteOpenHelper(context.applicationContext, "trading.db", null, 5), TrackingLedger {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE forecast (id TEXT PRIMARY KEY NOT NULL, asset TEXT NOT NULL, tf INTEGER NOT NULL, setup TEXT NOT NULL, phase TEXT NOT NULL, side TEXT NOT NULL, version TEXT NOT NULL, created INTEGER NOT NULL, entry REAL NOT NULL, stop REAL NOT NULL, tp1 REAL NOT NULL, tp2 REAL NOT NULL, tp3 REAL NOT NULL, route TEXT NOT NULL)")
        db.execSQL("CREATE TABLE outcome (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL REFERENCES forecast(id), closed INTEGER NOT NULL, net_r REAL NOT NULL, mode TEXT NOT NULL)")
        db.execSQL("CREATE INDEX forecast_key ON forecast(asset,tf,setup,phase,side,version)")
        createTracking(db)
        createFilter(db)
        createPaper(db)
        createRisk(db)
    }
    private fun createTracking(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE tracking (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), published INTEGER NOT NULL, status TEXT NOT NULL, entered INTEGER, actual_entry REAL, hits INTEGER NOT NULL, ended INTEGER, exit REAL, net_r REAL)")
        db.execSQL("CREATE INDEX tracking_status ON tracking(status)")
    }
    private fun createFilter(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE filter_policy (id INTEGER PRIMARY KEY CHECK(id=1), enabled INTEGER NOT NULL, watch INTEGER NOT NULL, losses INTEGER NOT NULL, block_ms INTEGER NOT NULL, wins INTEGER NOT NULL, restore INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE filter_control (key TEXT PRIMARY KEY NOT NULL, reset_count INTEGER NOT NULL, disabled INTEGER NOT NULL)")
    }
    private fun createPaper(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE paper_position (id TEXT PRIMARY KEY REFERENCES forecast(id), asset TEXT NOT NULL, side TEXT NOT NULL, opened INTEGER NOT NULL, entry REAL NOT NULL, qty REAL NOT NULL, fee_rate REAL NOT NULL, hits INTEGER NOT NULL, remaining REAL NOT NULL, realized REAL NOT NULL, fees REAL NOT NULL, status TEXT NOT NULL, ended INTEGER, exit REAL)")
        db.execSQL("CREATE TABLE paper_config (id INTEGER PRIMARY KEY CHECK(id=1), enabled INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX paper_asset ON paper_position(asset,status)")
    }
    private fun createRisk(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE paper_position ADD COLUMN break_even INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE paper_position ADD COLUMN close_reason TEXT")
        db.execSQL("CREATE TABLE risk_policy (id INTEGER PRIMARY KEY CHECK(id=1), notional REAL NOT NULL, risk_pct REAL NOT NULL, daily_loss REAL NOT NULL, max_positions INTEGER NOT NULL, break_even INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion in 1..4 && newVersion == 5); if(oldVersion == 1) createTracking(db); if(oldVersion < 3) createFilter(db); if(oldVersion < 4) createPaper(db); createRisk(db)
    }
    @Synchronized override fun <T> transaction(block: LedgerTransaction.() -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { val value = Tx(db).block(); db.setTransactionSuccessful(); return value }
        finally { db.endTransaction() }
    }
    @Synchronized override fun <T> trackingTransaction(block: TrackingTransaction.() -> T): T {
        val db=writableDatabase; db.beginTransaction()
        try { val value=Tx(db).block(); db.setTransactionSuccessful(); return value } finally { db.endTransaction() }
    }
    private class Tx(private val db: SQLiteDatabase) : TrackingTransaction, FilterPolicyTransaction, RiskTransaction, StatisticsTransaction {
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
        private fun Cursor.optionalLong(name: String): Long? = getColumnIndexOrThrow(name).let { if(isNull(it)) null else getLong(it) }
        private fun Cursor.optionalDouble(name: String): Double? = getColumnIndexOrThrow(name).let { if(isNull(it)) null else getDouble(it) }
        private fun Cursor.readTracked(): TrackedForecast = TrackedForecast(readForecast(),l("published"),ForecastStatus.valueOf(s("status")),optionalLong("entered"),optionalDouble("actual_entry"),l("hits").toInt(),optionalLong("ended"),optionalDouble("exit"),optionalDouble("net_r"))
        private val selectTracked="SELECT f.*,t.published,t.status,t.entered,t.actual_entry,t.hits,t.ended,t.exit,t.net_r FROM tracking t JOIN forecast f ON f.id=t.id"
        override fun tracked(id: String): TrackedForecast? = db.rawQuery("$selectTracked WHERE t.id=?",arrayOf(id)).use { if(it.moveToFirst()) it.readTracked() else null }
        override fun openTracked(): List<TrackedForecast> = db.rawQuery("$selectTracked WHERE t.status IN ('WAITING','ACTIVE')",null).use { c -> buildList { while(c.moveToNext()) add(c.readTracked()) } }
        override fun listTracked(workingOnly: Boolean,limit: Int): List<TrackedForecast> = db.rawQuery(selectTracked+(if(workingOnly) " WHERE f.route='WORKING'" else "")+" ORDER BY t.published DESC LIMIT ?",arrayOf(limit.toString())).use { c -> buildList { while(c.moveToNext()) add(c.readTracked()) } }
        override fun saveTracked(f: TrackedForecast) {
            val v=ContentValues().apply {
                put("id",f.candidate.id); put("published",f.publishedAt); put("status",f.status.name); put("hits",f.hits)
                put("entered",f.enteredAt); put("actual_entry",f.entry); put("ended",f.endedAt); put("exit",f.exit); put("net_r",f.netR)
            }
            if(db.update("tracking",v,"id=?",arrayOf(f.candidate.id))==0) db.insertOrThrow("tracking",null,v)
        }
        private fun keyString(k: SignalKey) = org.json.JSONArray(listOf(k.asset,k.timeframeMs,k.setup.name,k.phase.name,k.side.name,k.version)).toString()
        override fun filterPolicy(): FilterPolicy = db.rawQuery("SELECT * FROM filter_policy WHERE id=1",null).use { c ->
            if (!c.moveToFirst()) FilterPolicy() else FilterPolicy(FilterConfig(c.l("watch").toInt(),c.l("losses").toInt(),c.l("block_ms"),c.l("wins").toInt(),c.l("restore")!=0L),c.l("enabled")!=0L)
        }
        override fun saveFilterPolicy(value: FilterPolicy) {
            val c=value.config
            check(db.insertWithOnConflict("filter_policy",null,ContentValues().apply {
                put("id",1); put("enabled",if(value.enabled) 1 else 0); put("watch",c.watchLosses); put("losses",c.blockLosses); put("block_ms",c.minBlockMs); put("wins",c.restoreWins); put("restore",if(c.autoRestore) 1 else 0)
            },SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        }
        override fun filterControl(key: SignalKey): FilterControl = db.rawQuery("SELECT * FROM filter_control WHERE key=?",arrayOf(keyString(key))).use { c ->
            if(!c.moveToFirst()) FilterControl() else FilterControl(c.l("reset_count").toInt(),c.l("disabled")!=0L)
        }
        override fun saveFilterControl(key: SignalKey,value: FilterControl) {
            check(db.insertWithOnConflict("filter_control",null,ContentValues().apply {
                put("key",keyString(key)); put("reset_count",value.resetCount); put("disabled",if(value.disabled) 1 else 0)
            },SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        }
        override fun filterKeys(): List<SignalKey> = db.rawQuery("SELECT DISTINCT asset,tf,setup,phase,side,version FROM forecast ORDER BY asset,tf,setup,phase,side,version",null).use { c ->
            buildList { while(c.moveToNext()) add(SignalKey(c.s("asset"),c.l("tf"),Setup.valueOf(c.s("setup")),Phase.valueOf(c.s("phase")),Side.valueOf(c.s("side")),c.s("version"))) }
        }
        private fun Cursor.readPaper() = PaperPosition(s("id"),s("asset"),Side.valueOf(s("side")),l("opened"),d("entry"),d("qty"),d("fee_rate"),l("hits").toInt(),d("remaining"),d("realized"),d("fees"),PaperStatus.valueOf(s("status")),optionalLong("ended"),optionalDouble("exit"),l("break_even")!=0L,getString(getColumnIndexOrThrow("close_reason")))
        override fun paperPosition(id: String) = db.rawQuery("SELECT * FROM paper_position WHERE id=?",arrayOf(id)).use { if(it.moveToFirst()) it.readPaper() else null }
        override fun savePaperPosition(p: PaperPosition) {
            val v=ContentValues().apply { put("id",p.id); put("asset",p.asset); put("side",p.side.name); put("opened",p.openedAt); put("entry",p.entry); put("qty",p.quantity); put("fee_rate",p.feeRate); put("hits",p.hits); put("remaining",p.remaining); put("realized",p.realized); put("fees",p.fees); put("status",p.status.name); put("ended",p.endedAt); put("exit",p.exit); put("break_even",if(p.breakEven)1 else 0); put("close_reason",p.closeReason) }
            if(db.update("paper_position",v,"id=?",arrayOf(p.id))==0) db.insertOrThrow("paper_position",null,v)
        }
        override fun paperAccount(): PaperAccount = db.rawQuery("SELECT COALESCE(SUM(realized),0), COALESCE(SUM(entry*remaining),0), COALESCE(SUM(CASE WHEN status='OPEN' THEN 1 ELSE 0 END),0), COALESCE(SUM(CASE WHEN status='UNVERIFIED' THEN 1 ELSE 0 END),0), COALESCE(SUM(CASE WHEN status='CLOSED' THEN 1 ELSE 0 END),0), COALESCE(SUM(fees),0) FROM paper_position",null).use { it.moveToFirst(); PaperAccount(1000.0+it.getDouble(0),it.getDouble(1),it.getInt(2),it.getInt(3),it.getInt(4),it.getDouble(5)) }
        override fun paperAssetBusy(asset: String) = db.rawQuery("SELECT 1 FROM paper_position WHERE asset=? AND status!='CLOSED' LIMIT 1",arrayOf(asset)).use { it.moveToFirst() }
        override fun paperPositions(limit: Int) = db.rawQuery("SELECT * FROM paper_position ORDER BY CASE WHEN status='CLOSED' THEN 1 ELSE 0 END,opened DESC LIMIT ?",arrayOf(limit.toString())).use { c -> buildList { while(c.moveToNext()) add(c.readPaper()) } }
        override fun paperEnabled() = db.rawQuery("SELECT enabled FROM paper_config WHERE id=1",null).use { !it.moveToFirst() || it.getInt(0)!=0 }
        override fun setPaperEnabled(enabled: Boolean) { check(db.insertWithOnConflict("paper_config",null,ContentValues().apply { put("id",1); put("enabled",if(enabled) 1 else 0) },SQLiteDatabase.CONFLICT_REPLACE)!=-1L) }
        override fun riskPolicy(): RiskPolicy = db.rawQuery("SELECT * FROM risk_policy WHERE id=1",null).use { c -> if(!c.moveToFirst()) RiskPolicy() else RiskPolicy(c.d("notional"),c.d("risk_pct"),c.d("daily_loss"),c.l("max_positions").toInt(),c.l("break_even")!=0L) }
        override fun saveRiskPolicy(value: RiskPolicy) { check(db.insertWithOnConflict("risk_policy",null,ContentValues().apply { put("id",1); put("notional",value.maxNotional); put("risk_pct",value.riskPercent); put("daily_loss",value.dailyLoss); put("max_positions",value.maxPositions); put("break_even",if(value.breakEven)1 else 0) },SQLiteDatabase.CONFLICT_REPLACE)!=-1L) }
        override fun closedNetSince(time: Long): Double = db.rawQuery("SELECT COALESCE(SUM(realized),0) FROM paper_position WHERE status='CLOSED' AND ended>=?",arrayOf(time.toString())).use { it.moveToFirst(); it.getDouble(0) }
        override fun uncertainPositions(asset: String): List<PaperPosition> = db.rawQuery("SELECT * FROM paper_position WHERE asset=? AND status='UNVERIFIED'",arrayOf(asset)).use { c -> buildList { while(c.moveToNext()) add(c.readPaper()) } }
        override fun statistics(): StatisticsSnapshot {
            val builder=ClosedStatsBuilder()
            db.rawQuery("SELECT f.setup,f.version,p.ended,p.realized,p.fees FROM paper_position p JOIN forecast f ON f.id=p.id WHERE p.status='CLOSED' AND p.ended IS NOT NULL ORDER BY p.ended,p.id",null).use { c ->
                while(c.moveToNext()) builder.add(ClosedResult(MethodKey(Setup.valueOf(c.s("setup")),c.s("version")),c.l("ended"),c.d("realized"),c.d("fees")))
            }
            val working=linkedMapOf<MethodKey,ResultStats>(); val shadow=linkedMapOf<MethodKey,ResultStats>()
            db.rawQuery("SELECT f.setup,f.version,o.mode,o.net_r FROM outcome o JOIN forecast f ON f.id=o.id ORDER BY o.seq",null).use { c ->
                while(c.moveToNext()) {
                    val key=MethodKey(Setup.valueOf(c.s("setup")),c.s("version"))
                    val map=if(c.s("mode")==OutcomeMode.WORKING.name) working else shadow
                    map[key]=(map[key]?:ResultStats()).add(c.d("net_r"))
                }
            }
            return StatisticsSnapshot(builder.build(),ForecastMethodStats(working,shadow))
        }
        override fun closedPaperPage(limit:Int,offset:Int):List<PaperPosition> = db.rawQuery("SELECT * FROM paper_position WHERE status='CLOSED' ORDER BY ended DESC,id DESC LIMIT ? OFFSET ?",arrayOf(limit.toString(),offset.toString())).use { c -> buildList { while(c.moveToNext()) add(c.readPaper()) } }
        private fun count(sql: String): Int = db.rawQuery(sql,null).use { it.moveToFirst(); it.getInt(0) }
        override fun summary() = LedgerSummary(count("SELECT COUNT(*) FROM forecast WHERE route='WORKING'"),count("SELECT COUNT(*) FROM forecast WHERE route='SHADOW'"),count("SELECT COUNT(*) FROM outcome"))
    }
}
