package mobile.trading

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import core.*

private fun readPreEntryProfile(db:SQLiteDatabase,setup:String,tf:Long,version:String):PreEntryProfile?=
    db.rawQuery("SELECT p.created,p.reviewed,p.weights,p.stage,p.samples FROM preentry_profile p JOIN execution_profile_epoch e ON e.setup=p.setup AND e.tf=p.tf AND e.version=p.version AND e.created=p.created AND e.epoch=3 WHERE p.setup=? AND p.tf=? AND p.version=? ORDER BY p.created DESC LIMIT 1",arrayOf(setup,tf.toString(),version)).use{c->
        if(!c.moveToFirst())null else PreEntryProfile(c.getLong(0),c.getLong(1),c.getString(2).split(",").map{it.toDouble()},DeploymentStage.valueOf(c.getString(3)),c.getInt(4))
    }


private fun readQualityMinimum(db:SQLiteDatabase,mode:String):Int{
    require(mode in setOf("VIRTUAL","LIVE"))
    return db.rawQuery("SELECT minimum FROM quality_entry_policy WHERE mode=?",arrayOf(mode)).use{if(it.moveToFirst())it.getInt(0)else 0}
}
private fun readQualityDecision(db:SQLiteDatabase,id:String):EntryQualityDecision?=db.rawQuery("SELECT score,measured,virtual_min,live_min FROM quality_entry_decision WHERE id=?",arrayOf(id)).use{c->
    if(!c.moveToFirst())null else EntryQualityDecision(if(c.isNull(0))null else c.getInt(0),if(c.isNull(1))null else c.getLong(1),c.getInt(2),c.getInt(3))
}
internal data class ForecastReportCounts(val total:Int,val hits:List<Int>,val stops:Int)
internal data class QualityCohort(val minimum:Int,val cohort:String,val signals:Int,val wallet:Int,val control:Int,val verified:Int,val wins:Int,val netR:Double,val walletNet:Double,val controlNet:Double,val hits:List<Int>)

class SqlLedger(context: Context, databaseName:String="trading.db") : SQLiteOpenHelper(context.applicationContext, databaseName, null, 28), TrackingLedger {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onOpen(db:SQLiteDatabase){
        super.onOpen(db)
        if(!db.isReadOnly){
            // Repair legacy WAITING_RETRY rows left behind by INSERT OR IGNORE.
            // Existing execution evidence takes precedence; never create a retroactive fill.
            db.beginTransaction()
            try{
                db.execSQL("UPDATE virtual_entry_audit SET result='OPENED' WHERE result='WAITING_RETRY' AND EXISTS(SELECT 1 FROM paper_position p WHERE p.id=virtual_entry_audit.id)")
                db.execSQL("UPDATE virtual_entry_audit SET result=CASE WHEN EXISTS(SELECT 1 FROM quality_entry_decision d WHERE d.id=virtual_entry_audit.id AND d.virtual_min>0 AND (d.score IS NULL OR d.score<d.virtual_min)) THEN 'QUALITY_CONTROL_OPENED' ELSE 'SHADOW_OPENED' END WHERE result='WAITING_RETRY' AND EXISTS(SELECT 1 FROM shadow_position p WHERE p.id=virtual_entry_audit.id)")
                db.execSQL("UPDATE virtual_entry_audit SET result='RETRY_CANCELLED' WHERE result='WAITING_RETRY' AND EXISTS(SELECT 1 FROM tracking t WHERE t.id=virtual_entry_audit.id AND (t.status!='ACTIVE' OR t.hits>0 OR t.entered IS NULL))")
                db.execSQL("UPDATE virtual_entry_audit SET result='RETRY_EXPIRED' WHERE result='WAITING_RETRY' AND EXISTS(SELECT 1 FROM tracking t WHERE t.id=virtual_entry_audit.id AND t.status='ACTIVE' AND t.hits=0 AND t.entered<?)",arrayOf<Any>(System.currentTimeMillis()-VirtualEntryWindow.DURATION))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE forecast (id TEXT PRIMARY KEY NOT NULL, asset TEXT NOT NULL, tf INTEGER NOT NULL, setup TEXT NOT NULL, phase TEXT NOT NULL, side TEXT NOT NULL, version TEXT NOT NULL, created INTEGER NOT NULL, entry REAL NOT NULL, stop REAL NOT NULL, tp1 REAL NOT NULL, tp2 REAL NOT NULL, tp3 REAL NOT NULL, route TEXT NOT NULL)")
        db.execSQL("CREATE TABLE outcome (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL REFERENCES forecast(id), closed INTEGER NOT NULL, net_r REAL NOT NULL, mode TEXT NOT NULL)")
        db.execSQL("CREATE INDEX forecast_key ON forecast(asset,tf,setup,phase,side,version)")
        createTracking(db)
        createFilter(db)
        createPaper(db)
        createRisk(db)
        createWallet(db)
        createCapitalCycles(db)
        createQualityEntry(db)
        createEvents(db)
        createVirtualEvidence(db)
        createFundingJournal(db)
        createTargetPlan(db)
        createEntryAudit(db)
        createRiskTargets(db)
        createSizing(db)
        createAmountMode(db)
        createNetRR(db)
        createTradeLoss(db)
        createQuality(db)
        createStructural(db)
        createStopTrials(db)
        createAdaptiveQuality(db)
        createExecutionPairs(db)
        createAdaptiveDeployment(db)
        createQualityContext(db)
        createPreEntryFits(db)
        createPreEntryDeployment(db)
        createExecutionEpoch(db)
    }
    private fun createPreEntryDeployment(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE preentry_profile (setup TEXT NOT NULL, tf INTEGER NOT NULL, version TEXT NOT NULL, created INTEGER NOT NULL, reviewed INTEGER NOT NULL, weights TEXT NOT NULL, stage TEXT NOT NULL, samples INTEGER NOT NULL, PRIMARY KEY(setup,tf,version,created))")
        db.execSQL("CREATE TABLE preentry_score (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast_quality(id), measured INTEGER NOT NULL, profile_created INTEGER NOT NULL, stage TEXT NOT NULL, baseline REAL NOT NULL, trial REAL NOT NULL, effective REAL NOT NULL)")
    }
    private fun createPreEntryFits(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE preentry_fit (setup TEXT NOT NULL, tf INTEGER NOT NULL, version TEXT NOT NULL, evaluated INTEGER NOT NULL, sample INTEGER NOT NULL, source_seq INTEGER NOT NULL, weights TEXT NOT NULL, training INTEGER NOT NULL, validation INTEGER NOT NULL, baseline_corr REAL, trial_corr REAL, accepted INTEGER NOT NULL, reason TEXT NOT NULL, PRIMARY KEY(setup,tf,version))")
    }
    private fun createQualityContext(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE quality_context (id TEXT NOT NULL REFERENCES forecast_quality(id), kind TEXT NOT NULL, measured INTEGER NOT NULL, structure REAL, higher REAL, liquidity REAL, impulse REAL, entry REAL, experience REAL, sample INTEGER NOT NULL, liquidity_detail TEXT, experience_detail TEXT, PRIMARY KEY(id,kind))")
    }
    private fun createAdaptiveDeployment(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE adaptive_deployment (id TEXT PRIMARY KEY NOT NULL REFERENCES adaptive_quality(id), profile_id TEXT REFERENCES adaptive_quality(id), stage TEXT NOT NULL, score REAL NOT NULL, trial REAL NOT NULL, samples INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX deployment_profile ON adaptive_deployment(profile_id)")
    }
    private fun createExecutionPairs(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE execution_pair (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), variant TEXT NOT NULL, opened INTEGER NOT NULL, state TEXT NOT NULL, budget REAL NOT NULL, payload TEXT NOT NULL, checked INTEGER NOT NULL DEFAULT 0, reason TEXT NOT NULL DEFAULT '', base_r REAL, alt_r REAL)")
    }
    private fun createAdaptiveQuality(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE adaptive_quality (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), model INTEGER NOT NULL, measured INTEGER NOT NULL, weights TEXT NOT NULL, baseline REAL NOT NULL, adjusted REAL NOT NULL, training INTEGER NOT NULL, validation INTEGER NOT NULL, base_corr REAL, trial_corr REAL, accepted INTEGER NOT NULL, reason TEXT NOT NULL)")
    }
    private fun createStopTrials(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE stop_trial (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), stop REAL NOT NULL, status TEXT NOT NULL, entered INTEGER, actual_entry REAL, hits INTEGER NOT NULL, ended INTEGER, net_r REAL)")
    }
    private fun createStructural(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE structural_trial (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), tp1 REAL NOT NULL, tp2 REAL NOT NULL, tp3 REAL NOT NULL, status TEXT NOT NULL, entered INTEGER, actual_entry REAL, hits INTEGER NOT NULL, ended INTEGER, net_r REAL)")
    }
    private fun createQuality(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE forecast_quality (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), measured INTEGER NOT NULL, model INTEGER NOT NULL, structure REAL, higher REAL, liquidity REAL, impulse REAL, entry REAL, experience REAL, sample INTEGER NOT NULL, score REAL)")
    }
    private fun createTradeLoss(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE risk_trade_loss (id INTEGER PRIMARY KEY CHECK(id=1), maximum REAL NOT NULL CHECK(maximum>=0 AND maximum<=1000000))")
    }
    private fun createNetRR(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE risk_net_rr (id INTEGER PRIMARY KEY CHECK(id=1), minimum REAL NOT NULL CHECK(minimum>=1.5 AND minimum<=5.0))")
    }
    private fun createAmountMode(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE risk_amount_mode (id INTEGER PRIMARY KEY CHECK(id=1), enabled INTEGER NOT NULL CHECK(enabled IN (0,1)))")
    }
    private fun createSizing(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE risk_sizing (id INTEGER PRIMARY KEY CHECK(id=1), mode TEXT NOT NULL CHECK(mode IN ('RISK','FIXED_MARGIN')))")
    }
    private fun createRiskTargets(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE risk_target_count (id INTEGER PRIMARY KEY CHECK(id=1), count INTEGER NOT NULL CHECK(count BETWEEN 0 AND 3))")
    }
    private fun createEntryAudit(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE virtual_entry_audit (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), result TEXT NOT NULL)")
    }
    private fun createTargetPlan(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE virtual_target_plan (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), q1 REAL NOT NULL, q2 REAL NOT NULL, q3 REAL NOT NULL, stage INTEGER NOT NULL)")
    }
    private fun createFundingJournal(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE virtual_funding_state (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), state TEXT NOT NULL, checked INTEGER NOT NULL DEFAULT 0, reason TEXT NOT NULL DEFAULT '', net REAL)")
        db.execSQL("CREATE INDEX funding_pending ON virtual_funding_state(state,checked)")
        db.execSQL("CREATE TABLE virtual_fill (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL REFERENCES virtual_funding_state(id), time INTEGER NOT NULL, kind TEXT NOT NULL, qty REAL NOT NULL, price REAL NOT NULL, fee REAL NOT NULL)")
        db.execSQL("CREATE INDEX virtual_fill_id ON virtual_fill(id,seq)")
        db.execSQL("CREATE TABLE virtual_funding_charge (id TEXT NOT NULL REFERENCES virtual_funding_state(id), time INTEGER NOT NULL, rate REAL NOT NULL, mark REAL NOT NULL, qty REAL NOT NULL, amount REAL NOT NULL, PRIMARY KEY(id,time))")
    }
    private fun createVirtualEvidence(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE virtual_filter_result (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL REFERENCES forecast(id), closed INTEGER NOT NULL, net_r REAL NOT NULL, mode TEXT NOT NULL)")
        db.execSQL("CREATE TABLE shadow_position (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), asset TEXT NOT NULL, side TEXT NOT NULL, opened INTEGER NOT NULL, entry REAL NOT NULL, qty REAL NOT NULL, fee_rate REAL NOT NULL, hits INTEGER NOT NULL, remaining REAL NOT NULL, realized REAL NOT NULL, fees REAL NOT NULL, status TEXT NOT NULL, ended INTEGER, exit REAL, break_even INTEGER NOT NULL, close_reason TEXT, leverage INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX shadow_active ON shadow_position(status,asset)")
        // A reset offset from the forecast journal is not meaningful in the financial journal.
        db.execSQL("UPDATE filter_control SET reset_count=0")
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
    private fun createWallet(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE virtual_account (id INTEGER PRIMARY KEY AUTOINCREMENT, initial REAL NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("INSERT INTO virtual_account(id,initial,created) VALUES(1,1000,0)")
        db.execSQL("CREATE TABLE virtual_deposit (id INTEGER PRIMARY KEY AUTOINCREMENT, account_id INTEGER NOT NULL REFERENCES virtual_account(id), amount REAL NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("ALTER TABLE paper_position ADD COLUMN account_id INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE paper_position ADD COLUMN leverage INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE risk_policy ADD COLUMN leverage INTEGER NOT NULL DEFAULT 1")
        db.execSQL("CREATE INDEX paper_account ON paper_position(account_id,status)")
    }
    private fun createCapitalCycles(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE virtual_withdrawal (id INTEGER PRIMARY KEY AUTOINCREMENT, account_id INTEGER NOT NULL REFERENCES virtual_account(id), amount REAL NOT NULL CHECK(amount>0), created INTEGER NOT NULL, net_before REAL NOT NULL, balance_after REAL NOT NULL, deposits_before REAL NOT NULL, automatic INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE virtual_auto_withdrawal (account_id INTEGER PRIMARY KEY REFERENCES virtual_account(id), enabled INTEGER NOT NULL, threshold REAL NOT NULL, amount REAL NOT NULL)")
    }
    private fun createQualityEntry(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE quality_entry_policy (mode TEXT PRIMARY KEY NOT NULL CHECK(mode IN ('VIRTUAL','LIVE')), minimum INTEGER NOT NULL CHECK(minimum BETWEEN 0 AND 100))")
        db.execSQL("CREATE TABLE quality_entry_decision (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), score INTEGER CHECK(score BETWEEN 0 AND 100), measured INTEGER, virtual_min INTEGER NOT NULL CHECK(virtual_min BETWEEN 0 AND 100), live_min INTEGER NOT NULL CHECK(live_min BETWEEN 0 AND 100))")
    }
    private fun createExecutionEpoch(db:SQLiteDatabase){
        // No backfill: prior forecasts and outcomes remain archive evidence.
        db.execSQL("CREATE TABLE execution_epoch (id TEXT PRIMARY KEY NOT NULL REFERENCES forecast(id), version INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE execution_profile_epoch (setup TEXT NOT NULL,tf INTEGER NOT NULL,version TEXT NOT NULL,created INTEGER NOT NULL,epoch INTEGER NOT NULL,PRIMARY KEY(setup,tf,version,created),FOREIGN KEY(setup,tf,version,created) REFERENCES preentry_profile(setup,tf,version,created))")
        db.execSQL("CREATE VIEW current_virtual_result AS SELECT v.* FROM virtual_filter_result v JOIN execution_epoch e ON e.id=v.id WHERE e.version=3")
        db.execSQL("CREATE TRIGGER execution_epoch_new AFTER INSERT ON forecast BEGIN INSERT INTO execution_epoch(id,version) VALUES(NEW.id,3); END")
        db.execSQL("CREATE TRIGGER execution_profile_epoch_new AFTER INSERT ON preentry_profile BEGIN INSERT INTO execution_profile_epoch(setup,tf,version,created,epoch) VALUES(NEW.setup,NEW.tf,NEW.version,NEW.created,3); END")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion in 1..27 && newVersion == 28)
        if(oldVersion == 1) createTracking(db)
        if(oldVersion < 3) createFilter(db)
        if(oldVersion < 4) createPaper(db)
        if(oldVersion < 5) createRisk(db)
        if(oldVersion < 6) createWallet(db)
        if(oldVersion<7)createEvents(db)
        if(oldVersion<8)createVirtualEvidence(db)
        if(oldVersion<9)createFundingJournal(db)
        if(oldVersion<10)createTargetPlan(db)
        if(oldVersion<11)createEntryAudit(db)
        if(oldVersion<12)createRiskTargets(db)
        if(oldVersion<13)createQuality(db)
        if(oldVersion<14)createStructural(db)
        if(oldVersion<15)createStopTrials(db)
        if(oldVersion<16)createAdaptiveQuality(db)
        if(oldVersion<17)createExecutionPairs(db)
        if(oldVersion<18)createAdaptiveDeployment(db)
        if(oldVersion<19)createQualityContext(db)
        if(oldVersion<20)createPreEntryFits(db)
        if(oldVersion<21)createPreEntryDeployment(db)
        if(oldVersion<22)createSizing(db)
        if(oldVersion<23)createAmountMode(db)
        if(oldVersion<24)createNetRR(db)
        if(oldVersion<25)createTradeLoss(db)
        if(oldVersion<26)createCapitalCycles(db)
        if(oldVersion<27)createQualityEntry(db)
        if(oldVersion<28){
            createExecutionEpoch(db)
            // Reset only derived current-epoch cursors, not user disables or old evidence.
            db.execSQL("UPDATE filter_control SET reset_count=0")
            db.delete("preentry_fit",null,null)
        }
    }
    private fun createEvents(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE monitor_event (seq INTEGER PRIMARY KEY AUTOINCREMENT, event_key TEXT NOT NULL UNIQUE, forecast_id TEXT NOT NULL REFERENCES forecast(id), asset TEXT NOT NULL, kind TEXT NOT NULL, happened INTEGER NOT NULL, message TEXT NOT NULL, handled INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX event_pending ON monitor_event(handled,seq)")
        fun trigger(name:String,operation:String,table:String,whenExpr:String,key:String,kind:String,time:String,message:String,working:Boolean=true) {
            val route=if(working) " AND f.route='WORKING'" else ""
            db.execSQL("CREATE TRIGGER $name AFTER $operation ON $table WHEN $whenExpr BEGIN INSERT OR IGNORE INTO monitor_event(event_key,forecast_id,asset,kind,happened,message) SELECT NEW.id||':'||($key),NEW.id,f.asset,'$kind',$time,$message FROM forecast f WHERE f.id=NEW.id$route; END")
        }
        trigger("event_publish","INSERT","tracking","NEW.status='WAITING'","'PUBLISHED'","FORECAST","NEW.published","f.side||' · новый прогноз'")
        trigger("event_entry","UPDATE","tracking","OLD.status='WAITING' AND NEW.status='ACTIVE'","'ENTRY'","FORECAST","NEW.entered","f.side||' · вход '||NEW.actual_entry")
        for(i in 1..3) trigger("event_tp$i","UPDATE","tracking","OLD.hits<$i AND NEW.hits>=$i","'TP$i'","FORECAST","COALESCE(NEW.ended,CAST(strftime('%s','now') AS INTEGER)*1000)","'Достигнута цель TP$i'")
        trigger("event_end","UPDATE","tracking","OLD.status IN ('WAITING','ACTIVE') AND NEW.status IN ('TARGETS','STOP','EXPIRED','CANCELLED','UNVERIFIED')","'END:'||NEW.status","FORECAST","NEW.ended","'Прогноз: '||NEW.status")
        trigger("event_paper_entry","INSERT","paper_position","NEW.status='OPEN'","'PAPER_ENTRY'","TRADE","NEW.opened","'Virtual · позиция открыта · '||NEW.side||' '||NEW.leverage||'x'",false)
        trigger("event_paper_close","UPDATE","paper_position","OLD.status!='CLOSED' AND NEW.status='CLOSED'","'PAPER_CLOSE'","TRADE","NEW.ended","'Virtual · '||COALESCE(NEW.close_reason,'CLOSED')||' · '||printf('%.2f',NEW.realized)||' USDT'",false)
    }
    @Synchronized internal fun pendingEvents(limit:Int=50):List<MonitorEvent> =
        writableDatabase.rawQuery("SELECT seq,forecast_id,asset,kind,happened,message,event_key FROM monitor_event WHERE handled=0 ORDER BY seq LIMIT ?",arrayOf(limit.coerceIn(1,100).toString())).use { c -> buildList {
            while(c.moveToNext()) add(MonitorEvent(c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getString(5),c.getString(6)))
        } }
    @Synchronized internal fun markEventHandled(seq:Long) {
        writableDatabase.update("monitor_event",ContentValues().apply{put("handled",1)},"seq=?",arrayOf(seq.toString()))
    }
    // All journal reads and writes use this helper's synchronized boundary.
    @Synchronized internal fun snapshotTo(destination:java.io.File) {
        val db=writableDatabase
        if(db.isWriteAheadLoggingEnabled) db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null).use { c -> check(c.moveToFirst() && c.getInt(0)==0) {"SQLite занят"} }
        val source=java.io.File(db.path)
        close()
        source.copyTo(destination,overwrite=true)
        SQLiteDatabase.openDatabase(destination.absolutePath,null,SQLiteDatabase.OPEN_READONLY).use { copy ->
            copy.rawQuery("PRAGMA quick_check",null).use { c -> check(c.moveToFirst() && c.getString(0)=="ok"){"Проверка копии SQLite не пройдена"} }
            check(copy.version==28){"Несовместимая версия снимка SQLite"}
        }
    }
    // Restore rows, not a live database file. SQLite rolls back the whole operation on error.
    @Synchronized internal fun restoreSnapshot(file:java.io.File,assets:Set<String>,applySettings:()->Unit={}){
        require(assets.size in 1..3 && assets.all{it.matches(Regex("[A-Z0-9]{1,20}USDT"))})
        val db=writableDatabase
        val restoredVersion=SQLiteDatabase.openDatabase(file.absolutePath,null,SQLiteDatabase.OPEN_READONLY).use{copy->
            check(copy.version in 7..28){"Несовместимая версия базы"}
            copy.rawQuery("PRAGMA integrity_check",null).use{c->check(c.moveToFirst()&&c.getString(0)=="ok"&&!c.moveToNext()){"База повреждена"}}
            copy.rawQuery("PRAGMA foreign_key_check",null).use{c->check(!c.moveToFirst()){"Нарушены связи базы"}}
            copy.rawQuery("SELECT f.asset FROM tracking t JOIN forecast f ON f.id=t.id WHERE t.status IN ('WAITING','ACTIVE') UNION SELECT asset FROM paper_position WHERE status!='CLOSED'",null).use{c->while(c.moveToNext())check(c.getString(0) in assets){"В архиве нет активного инструмента в избранном"}}
            copy.version
        }
        val tables=listOf("forecast","outcome","tracking","filter_policy","filter_control","virtual_account","virtual_deposit","paper_config","risk_policy","paper_position","monitor_event","virtual_filter_result","shadow_position","virtual_funding_state","virtual_fill","virtual_funding_charge","virtual_target_plan","virtual_entry_audit","risk_target_count","forecast_quality","structural_trial","stop_trial","adaptive_quality","execution_pair","adaptive_deployment","quality_context","preentry_fit","preentry_profile","preentry_score","risk_sizing","risk_amount_mode","risk_net_rr","risk_trade_loss","virtual_withdrawal","virtual_auto_withdrawal","quality_entry_policy","quality_entry_decision","execution_epoch","execution_profile_epoch")
        db.execSQL("ATTACH DATABASE ? AS restored",arrayOf(file.absolutePath))
        try{
            db.beginTransaction()
            try{
                fun schema(prefix:String)=db.rawQuery("SELECT type,name,sql FROM $prefix.sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY type,name",null).use{c->buildList{while(c.moveToNext())add(Triple(c.getString(0),c.getString(1),c.getString(2).trim()))}}
                val expected=schema("main")
                val newNames=(if(restoredVersion<8)setOf("virtual_filter_result","shadow_position","shadow_active")else emptySet())+(if(restoredVersion<9)setOf("virtual_funding_state","funding_pending","virtual_fill","virtual_fill_id","virtual_funding_charge")else emptySet())+(if(restoredVersion<10)setOf("virtual_target_plan")else emptySet())+(if(restoredVersion<11)setOf("virtual_entry_audit")else emptySet())+(if(restoredVersion<12)setOf("risk_target_count")else emptySet())+(if(restoredVersion<13)setOf("forecast_quality")else emptySet())+(if(restoredVersion<14)setOf("structural_trial")else emptySet())+(if(restoredVersion<15)setOf("stop_trial")else emptySet())+(if(restoredVersion<16)setOf("adaptive_quality")else emptySet())+(if(restoredVersion<17)setOf("execution_pair")else emptySet())+(if(restoredVersion<18)setOf("adaptive_deployment","deployment_profile")else emptySet())+(if(restoredVersion<19)setOf("quality_context")else emptySet())+(if(restoredVersion<20)setOf("preentry_fit")else emptySet())+(if(restoredVersion<21)setOf("preentry_profile","preentry_score")else emptySet())+(if(restoredVersion<22)setOf("risk_sizing")else emptySet())+(if(restoredVersion<23)setOf("risk_amount_mode")else emptySet())+(if(restoredVersion<24)setOf("risk_net_rr")else emptySet())+(if(restoredVersion<25)setOf("risk_trade_loss")else emptySet())+(if(restoredVersion<26)setOf("virtual_withdrawal","virtual_auto_withdrawal")else emptySet())+(if(restoredVersion<27)setOf("quality_entry_policy","quality_entry_decision")else emptySet())+(if(restoredVersion<28)setOf("execution_epoch","execution_profile_epoch","current_virtual_result","execution_epoch_new","execution_profile_epoch_new")else emptySet())
                check(expected.filterNot{it.second in newNames}==schema("restored")){"Схема архива не совпадает с приложением"}
                val triggers=expected.filter{it.first=="trigger"}
                triggers.forEach{db.execSQL("DROP TRIGGER "+it.second)}
                tables.asReversed().forEach{db.execSQL("DELETE FROM main.$it")}
                tables.filterNot{it in newNames}.forEach{db.execSQL("INSERT INTO main.$it SELECT * FROM restored.$it")}
                if(restoredVersion<28){db.execSQL("UPDATE filter_control SET reset_count=0");db.delete("preentry_fit",null,null)}
                db.execSQL("DELETE FROM main.sqlite_sequence")
                db.execSQL("INSERT INTO main.sqlite_sequence SELECT * FROM restored.sqlite_sequence")
                triggers.forEach{db.execSQL(it.third)}
                db.rawQuery("PRAGMA main.foreign_key_check",null).use{c->check(!c.moveToFirst()){"Нарушены связи восстановленной базы"}}
                db.rawQuery("SELECT COUNT(*) FROM virtual_account",null).use{c->check(c.moveToFirst()&&c.getInt(0)>0){"В архиве отсутствует виртуальный счёт"}}
                Tx(db).setPaperEnabled(false)
                db.execSQL("UPDATE virtual_auto_withdrawal SET enabled=0")
                db.execSQL("UPDATE monitor_event SET handled=1")
                applySettings()
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }finally{db.execSQL("DETACH DATABASE restored")}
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
    internal fun nextFundingJob(now:Long):VirtualFundingJob?=trackingTransaction{(this as Tx).nextFundingJob(now)}
    internal fun fundingFailure(job:VirtualFundingJob,now:Long,reason:String,terminal:Boolean=false)=trackingTransaction{(this as Tx).fundingFailure(job,now,reason,terminal)}
    internal fun settleFunding(job:VirtualFundingJob,rates:List<FundingRateRow>,now:Long)=trackingTransaction{(this as Tx).settleFunding(job,rates,now)}
    @Synchronized internal fun pendingPair(now:Long):PairFundingJob?=readableDatabase.rawQuery("SELECT id,payload,budget FROM execution_pair WHERE state='PENDING' AND checked<=? ORDER BY checked,id LIMIT 1",arrayOf((now-60_000L).toString())).use{c->if(c.moveToFirst())PairCodec.decode(c.getString(0),c.getString(1),c.getDouble(2))else null}
    @Synchronized internal fun pairFailure(job:PairFundingJob,now:Long,reason:String,terminal:Boolean=false){
        writableDatabase.update("execution_pair",ContentValues().apply{put("checked",now);put("reason",reason.take(200));if(terminal)put("state","UNVERIFIED")},"id=? AND state='PENDING' AND payload=?",arrayOf(job.id,job.payload))
    }
    @Synchronized internal fun settlePair(job:PairFundingJob,left:List<FundingRateRow>,right:List<FundingRateRow>,now:Long){
        val a=job.left.position.realized+VirtualFundingMath.calculate(job.left.position,job.left.fills,left).sumOf{it.amount}
        val z=job.right.position.realized+VirtualFundingMath.calculate(job.right.position,job.right.fills,right).sumOf{it.amount}
        check(job.budget>0&&a.isFinite()&&z.isFinite())
        writableDatabase.update("execution_pair",ContentValues().apply{put("checked",now);put("reason","");put("state","VERIFIED");put("base_r",a/job.budget);put("alt_r",z/job.budget)},"id=? AND state='PENDING' AND payload=?",arrayOf(job.id,job.payload))
    }
    @Synchronized internal fun executionPairStats(since:Long):Map<String,List<ExecutionPairStats>>{
        val q="SELECT f.setup,p.variant,COUNT(*),SUM(CASE WHEN p.state='VERIFIED' THEN 1 ELSE 0 END),AVG(CASE WHEN p.state='VERIFIED' THEN p.base_r END),AVG(CASE WHEN p.state='VERIFIED' THEN p.alt_r END),SUM(CASE WHEN p.state='VERIFIED' AND p.alt_r>p.base_r THEN 1 ELSE 0 END),SUM(CASE WHEN p.state='UNVERIFIED' THEN 1 ELSE 0 END),SUM(CASE WHEN p.state='PENDING' THEN 1 ELSE 0 END) FROM execution_pair p JOIN forecast f ON f.id=p.id WHERE p.opened>=? GROUP BY f.setup,p.variant"
        return readableDatabase.rawQuery(q,arrayOf(since.toString())).use{c->buildList{while(c.moveToNext())add(ExecutionPairStats(c.getString(0),c.getString(1),c.getInt(2),c.getInt(3),if(c.isNull(4))null else c.getDouble(4),if(c.isNull(5))null else c.getDouble(5),c.getInt(6),c.getInt(7),c.getInt(8)))}}.groupBy{it.setup}
    }
    @Synchronized internal fun analyticsProgress(now:Long):Map<String,List<TrainingProgress>>{
        val db=readableDatabase
        val groups=db.rawQuery("SELECT DISTINCT f.setup,f.tf,f.version FROM forecast f JOIN forecast_quality q ON q.id=f.id WHERE q.model=2 ORDER BY f.setup,f.tf,f.version",null).use{c->
            buildList{while(c.moveToNext())add(Triple(c.getString(0),c.getLong(1),c.getString(2)))}
        }
        return groups.map{(setup,tf,version)->
            val args=arrayOf(setup,tf.toString(),version,now.toString(),now.toString())
            val rows=db.rawQuery("SELECT q.measured,v.closed,q.structure,q.higher,q.liquidity,q.impulse,q.entry,q.experience,v.net_r FROM forecast_quality q JOIN forecast f ON f.id=q.id JOIN current_virtual_result v ON v.id=q.id WHERE q.model=2 AND q.score IS NOT NULL AND f.setup=? AND f.tf=? AND f.version=? AND f.route='WORKING' AND v.mode='WORKING' AND q.measured<? AND v.closed<? ORDER BY q.measured DESC,q.id DESC LIMIT 240",args).use{c->buildList{while(c.moveToNext()){
                val x=AdaptiveSample(c.getLong(0),c.getLong(1),(2..7).map{c.getDouble(it)},c.getDouble(8));if(x.valid)add(x)
            }}}
            val count=db.rawQuery("SELECT COUNT(*),COUNT(q.score),SUM(CASE WHEN q.score IS NOT NULL AND v.id IS NOT NULL THEN 1 ELSE 0 END) FROM forecast_quality q JOIN forecast f ON f.id=q.id LEFT JOIN current_virtual_result v ON v.id=f.id AND v.mode='WORKING' AND v.closed<? AND v.closed>q.measured WHERE q.model=2 AND f.setup=? AND f.tf=? AND f.version=? AND f.route='WORKING' AND q.measured<?",arrayOf(now.toString(),setup,tf.toString(),version,now.toString())).use{c->check(c.moveToFirst());Triple(c.getInt(0),c.getInt(1),c.getInt(2))}
            TrainingProgress(setup,tf,version,count.first,count.second,count.third,AdaptiveQuality.fit(rows.asReversed(),now))
        }.groupBy{it.setup}
    }
    /** Isolated retrospective fit of frozen pre-entry snapshots, never used by order routing.
     *  Older CURRENT rows have no compatible capture-version guarantee; report, don't mix them.
     */
    @Synchronized internal fun preEntryStudies(now:Long,evaluate:Boolean=true,includeIssues:Boolean=true):Map<String,List<PreEntryStudy>>{
        val db=readableDatabase
        val groups=db.rawQuery("SELECT DISTINCT setup,tf,version FROM forecast WHERE route='WORKING' ORDER BY setup,tf,version",null).use{c->
            buildList{while(c.moveToNext())add(Triple(c.getString(0),c.getLong(1),c.getString(2)))}
        }
        val full=QualityComponent.entries.joinToString(" AND "){"c."+it.column+" BETWEEN 0 AND 100"}
        val archiveFull=QualityComponent.entries.joinToString(" AND "){"cur."+it.column+" BETWEEN 0 AND 100"}
        val base="""WITH evidence AS (
            SELECT f.id,f.asset,t.published,t.entered,p.opened,p.ended,v.closed,v.net_r,c.measured,
            c.structure,c.higher,c.liquidity,c.impulse,c.entry,c.experience,
            CASE
                WHEN p.id IS NULL AND t.status IN ('WAITING','ACTIVE') THEN 'WAITING'
                WHEN p.id IS NULL THEN 'NO_EXECUTION'
                WHEN p.status='OPEN' THEN 'OPEN'
                WHEN p.status!='CLOSED' OR p.remaining!=0 THEN 'UNVERIFIED'
                WHEN funding.state IN ('OPEN','PENDING') THEN 'FUNDING'
                WHEN funding.state='UNVERIFIED' THEN 'UNVERIFIED_FUNDING'
                WHEN NOT EXISTS(SELECT 1 FROM execution_epoch ep WHERE ep.id=f.id AND ep.version=3) THEN 'LEGACY_EXECUTION'
                WHEN v.id IS NULL THEN 'NO_RESULT'
                WHEN v.closed>=? THEN 'NOT_YET'
                WHEN q.id IS NULL THEN 'NO_MEASUREMENT'
                WHEN q.model!=2 THEN 'LEGACY_MODEL'
                WHEN t.entered IS NULL OR t.published IS NULL THEN 'NO_ENTRY_TIME'
                WHEN c.id IS NULL AND ($archiveFull) THEN 'ARCHIVE_CURRENT'
                WHEN c.id IS NULL OR NOT ($full) OR c.structure IS NULL OR c.higher IS NULL OR c.liquidity IS NULL OR c.impulse IS NULL OR c.entry IS NULL OR c.experience IS NULL THEN 'NO_FULL_PREENTRY'
                WHEN c.measured<=t.published OR c.measured>=t.entered OR c.measured>=p.opened OR t.entered-c.measured>30000 OR p.ended IS NULL OR p.ended<p.opened OR v.closed<p.ended OR v.closed<=c.measured THEN 'INVALID_TIME'
                ELSE 'ELIGIBLE'
            END AS reason,COALESCE(a.result,'') AS entry_audit
            FROM forecast f
            LEFT JOIN tracking t ON t.id=f.id
            LEFT JOIN (SELECT id,opened,ended,status,remaining FROM paper_position UNION ALL SELECT id,opened,ended,status,remaining FROM shadow_position) p ON p.id=f.id
            LEFT JOIN virtual_funding_state funding ON funding.id=f.id
            LEFT JOIN current_virtual_result v ON v.id=f.id AND v.mode='WORKING'
            LEFT JOIN forecast_quality q ON q.id=f.id
            LEFT JOIN quality_context c ON c.id=q.id AND c.kind='PRE_ENTRY_FULL'
            LEFT JOIN quality_context cur ON cur.id=q.id AND cur.kind='CURRENT'
            LEFT JOIN virtual_entry_audit a ON a.id=f.id
            WHERE f.route='WORKING' AND f.setup=? AND f.tf=? AND f.version=?
        ) """
        return groups.map{(setup,tf,version)->
            val args=arrayOf(now.toString(),setup,tf.toString(),version)
            val counts=db.rawQuery(base+"SELECT reason,COUNT(*) FROM evidence GROUP BY reason",args).use{c->
                buildMap{while(c.moveToNext())put(c.getString(0),c.getInt(1))}
            }
            val rows=if(!evaluate)emptyList() else db.rawQuery(base+"SELECT measured,closed,structure,higher,liquidity,impulse,entry,experience,net_r FROM evidence WHERE reason='ELIGIBLE' ORDER BY measured DESC,id DESC LIMIT 240",args).use{c->buildList{while(c.moveToNext()){
                val sample=AdaptiveSample(c.getLong(0),c.getLong(1),(2..7).map{c.getDouble(it)},c.getDouble(8))
                if(sample.valid)add(sample)
            }}}
            val issues=if(!includeIssues)emptyList() else db.rawQuery(base+"SELECT asset,id,reason,entry_audit FROM evidence WHERE reason NOT IN ('ELIGIBLE','WAITING','OPEN') ORDER BY COALESCE(closed,ended,published,0) DESC,id DESC LIMIT 20",args).use{c->
                buildList{while(c.moveToNext())add(PreEntryIssue(c.getString(0),c.getString(1),c.getString(2),c.getString(3)))}
            }
            val checkpoint=readPreEntryFit(db,setup,tf,version)
            val fit=if(evaluate)AdaptiveQuality.fit(rows.asReversed(),now) else checkpoint?.fit?:AdaptiveQuality.fit(emptyList(),now)
            val profile=readPreEntryProfile(db,setup,tf,version)
            val forward=if(evaluate&&profile!=null&&profile.stage!=DeploymentStage.REJECTED&&now>=profile.reviewed){
                val future=db.rawQuery(base+"SELECT e.measured,e.closed,e.structure,e.higher,e.liquidity,e.impulse,e.entry,e.experience,e.net_r FROM evidence e JOIN preentry_score x ON x.id=e.id AND x.measured=e.measured WHERE e.reason='ELIGIBLE' AND x.profile_created=? AND e.measured>? ORDER BY e.measured DESC,e.id DESC LIMIT 240",args+arrayOf(profile.created.toString(),profile.created.toString())).use{c->buildList{while(c.moveToNext())add(AdaptiveSample(c.getLong(0),c.getLong(1),(2..7).map{c.getDouble(it)},c.getDouble(8)))}}.asReversed()
                PreEntryDeployment.evaluate(future,profile.created,now,profile.weights,profile.stage)
            }else null
            val renewal=if(evaluate&&profile?.stage==DeploymentStage.REJECTED)db.rawQuery(base+"SELECT COUNT(*) FROM evidence WHERE reason='ELIGIBLE' AND measured>?",args+profile.reviewed.toString()).use{c->check(c.moveToFirst());c.getInt(0)}else 0
            PreEntryStudy(setup,tf,version,counts,if(evaluate)rows.size else checkpoint?.sample?:0,fit,issues,checkpoint?.evaluated?:0L,checkpoint?.sourceSeq?:0L,profile,forward,renewal)
        }.groupBy{it.setup}
    }
    @Synchronized internal fun preEntryScore(id:String):PreEntryScore?=
        readableDatabase.rawQuery("SELECT measured,profile_created,stage,baseline,trial,effective FROM preentry_score WHERE id=?",arrayOf(id)).use{c->
            if(!c.moveToFirst())null else PreEntryScore(c.getLong(0),c.getLong(1),DeploymentStage.valueOf(c.getString(2)),c.getDouble(3),c.getDouble(4),c.getDouble(5))
        }
    private fun advancePreEntryProfile(db:SQLiteDatabase,r:PreEntryStudy,now:Long){
        val p=r.profile
        if(p!=null&&now<=p.reviewed)return
        if(p==null||p.stage==DeploymentStage.REJECTED){
            if(!r.fit.accepted||!PreEntryDeployment.validWeights(r.fit.weights)||(p!=null&&r.renewal<60))return
            db.insertOrThrow("preentry_profile",null,ContentValues().apply{
                put("setup",r.setup);put("tf",r.tf);put("version",r.version);put("created",now);put("reviewed",now)
                put("weights",r.fit.weights.joinToString(","));put("stage",DeploymentStage.PENDING.name);put("samples",0)
            })
        }else{
            val decision=r.forward?:return
            check(db.update("preentry_profile",ContentValues().apply{
                put("reviewed",now);put("stage",decision.stage.name);put("samples",decision.samples)
            },"setup=? AND tf=? AND version=? AND created=?",arrayOf(r.setup,r.tf.toString(),r.version,p.created.toString()))==1)
        }
    }
    private fun readPreEntryFit(db:SQLiteDatabase,setup:String,tf:Long,version:String):PreEntryCheckpoint?=
        db.rawQuery("SELECT evaluated,sample,source_seq,weights,training,validation,baseline_corr,trial_corr,accepted,reason FROM preentry_fit WHERE setup=? AND tf=? AND version=?",arrayOf(setup,tf.toString(),version)).use{c->
            if(!c.moveToFirst())null else PreEntryCheckpoint(c.getLong(0),c.getInt(1),c.getLong(2),AdaptiveFit(
                c.getString(3).split(",").map{it.toDouble()},c.getInt(4),c.getInt(5),if(c.isNull(6))null else c.getDouble(6),if(c.isNull(7))null else c.getDouble(7),c.getInt(8)!=0,AdaptiveReason.valueOf(c.getString(9))))
        }
    @Synchronized internal fun executionEvidenceCounts():Pair<Int,Int> = readableDatabase.rawQuery("SELECT (SELECT COUNT(*) FROM virtual_filter_result),(SELECT COUNT(*) FROM current_virtual_result)",null).use{c->check(c.moveToFirst());(c.getInt(0)-c.getInt(1)) to c.getInt(1)}
    @Synchronized internal fun verifiedWorkingSequence():Long=readableDatabase.rawQuery("SELECT COALESCE(MAX(seq),0) FROM current_virtual_result WHERE mode='WORKING'",null).use{c->check(c.moveToFirst());c.getLong(0)}
    /** Local training checkpoint; atomically replace derived fits, never evidence or execution rules. */
    @Synchronized internal fun refreshPreEntryFits(now:Long):Int{
        require(now>0)
        val db=writableDatabase
        db.beginTransaction()
        try{
            val seq=verifiedWorkingSequence()
            val studies=preEntryStudies(now,evaluate=true,includeIssues=false).values.flatten()
            db.delete("preentry_fit",null,null)
            studies.forEach{r->
                val fit=r.fit
                db.insertOrThrow("preentry_fit",null,ContentValues().apply{
                    put("setup",r.setup);put("tf",r.tf);put("version",r.version);put("evaluated",now)
                    put("sample",r.sample);put("source_seq",seq);put("weights",fit.weights.joinToString(","))
                    put("training",fit.training);put("validation",fit.validation)
                    put("baseline_corr",fit.baselineCorrelation);put("trial_corr",fit.trialCorrelation)
                    put("accepted",if(fit.accepted)1 else 0);put("reason",fit.reason.name)
                })
                advancePreEntryProfile(db,r,now)
            }
            db.setTransactionSuccessful()
            return studies.size
        }finally{db.endTransaction()}
    }
    @Synchronized internal fun pairReviews(now:Long):Map<String,List<VariantReview>>{
        val db=readableDatabase
        val groups=db.rawQuery("SELECT DISTINCT f.setup,f.tf,f.version,p.variant FROM execution_pair p JOIN forecast f ON f.id=p.id ORDER BY f.setup,f.tf,f.version,p.variant",null).use{c->buildList{while(c.moveToNext())add(listOf(c.getString(0),c.getString(1),c.getString(2),c.getString(3)))}} 
        return groups.map{g->
            val rows=db.rawQuery("SELECT p.id,p.opened,p.checked,p.base_r,p.alt_r FROM execution_pair p JOIN forecast f ON f.id=p.id WHERE f.setup=? AND f.tf=? AND f.version=? AND p.variant=? AND p.state='VERIFIED' AND EXISTS(SELECT 1 FROM execution_epoch ep WHERE ep.id=p.id AND ep.version=3) AND p.base_r IS NOT NULL AND p.alt_r IS NOT NULL AND p.checked<? ORDER BY p.opened DESC,p.id DESC LIMIT 240",(g+now.toString()).toTypedArray()).use{c->buildList{while(c.moveToNext())add(PairEvidence(c.getString(0),c.getLong(1),c.getLong(2),c.getDouble(3),c.getDouble(4))) }}
            VariantReview(g[0],g[1].toLong(),g[2],g[3],PairEvidenceReview.evaluate(rows,now))
        }.groupBy{it.setup}
    }
    @Synchronized internal fun stopTrial(id:String):Double?=readableDatabase.rawQuery("SELECT stop FROM stop_trial WHERE id=?",arrayOf(id)).use{c->if(c.moveToFirst())c.getDouble(0)else null}
    @Synchronized internal fun stopStats(since:Long):List<StructuralStatsRow>{
        val paired="a.net_r IS NOT NULL AND t.net_r IS NOT NULL AND a.status IN ('TARGETS','STOP') AND t.status IN ('TARGETS','STOP') AND a.entered=t.entered AND a.actual_entry=t.actual_entry AND ABS(t.actual_entry-f.stop)>0"
        val comparable="a.net_r*ABS(a.actual_entry-a.stop)/ABS(t.actual_entry-f.stop)"
        val query="SELECT f.setup,COUNT(a.id),SUM(CASE WHEN "+paired+" THEN 1 ELSE 0 END),AVG(CASE WHEN "+paired+" THEN t.net_r END),AVG(CASE WHEN "+paired+" THEN "+comparable+" END),SUM(CASE WHEN "+paired+" AND "+comparable+">t.net_r THEN 1 ELSE 0 END),SUM(CASE WHEN a.status='UNVERIFIED' THEN 1 ELSE 0 END) FROM stop_trial a JOIN forecast f ON a.id=f.id JOIN tracking t ON a.id=t.id WHERE t.published>=? GROUP BY f.setup"
        return readableDatabase.rawQuery(query,arrayOf(since.toString())).use{c->buildList{while(c.moveToNext())add(StructuralStatsRow(c.getString(0),c.getInt(1),c.getInt(2),if(c.isNull(3))null else c.getDouble(3),if(c.isNull(4))null else c.getDouble(4),c.getInt(5),c.getInt(6)))}}
    }
    @Synchronized internal fun expectation(since:Long):Map<String,ExperienceEstimate>{
        val values=linkedMapOf<String,MutableList<Double>>()
        readableDatabase.rawQuery("SELECT f.setup,v.net_r FROM current_virtual_result v JOIN forecast f ON f.id=v.id JOIN tracking t ON f.id=t.id WHERE v.mode='WORKING' AND f.route='WORKING' AND t.published>=? ORDER BY v.closed DESC,v.seq DESC",arrayOf(since.toString())).use{c->while(c.moveToNext()){val list=values.getOrPut(c.getString(0)){mutableListOf()};if(list.size<100)list.add(c.getDouble(1))}}
        return values.mapValues{ExperienceEstimate.of(it.value)}
    }
    @Synchronized internal fun structuralTrial(id:String):StructuralTrialView?=readableDatabase.rawQuery("SELECT tp1,tp2,tp3,status,hits,net_r FROM structural_trial WHERE id=?",arrayOf(id)).use{c->if(c.moveToFirst())StructuralTrialView((0..2).map{c.getDouble(it)},c.getString(3),c.getInt(4),if(c.isNull(5))null else c.getDouble(5))else null}
    @Synchronized internal fun structuralStats(since:Long):List<StructuralStatsRow>{
        val paired="a.net_r IS NOT NULL AND t.net_r IS NOT NULL AND a.status IN ('TARGETS','STOP') AND t.status IN ('TARGETS','STOP') AND a.entered=t.entered AND a.actual_entry=t.actual_entry"
        val query="SELECT f.setup,COUNT(a.id),SUM(CASE WHEN "+paired+" THEN 1 ELSE 0 END),AVG(CASE WHEN "+paired+" THEN t.net_r END),AVG(CASE WHEN "+paired+" THEN a.net_r END),SUM(CASE WHEN "+paired+" AND a.net_r>t.net_r THEN 1 ELSE 0 END),SUM(CASE WHEN a.status='UNVERIFIED' THEN 1 ELSE 0 END) FROM structural_trial a JOIN forecast f ON a.id=f.id JOIN tracking t ON a.id=t.id WHERE t.published>=? GROUP BY f.setup"
        return readableDatabase.rawQuery(query,arrayOf(since.toString())).use{c->buildList{while(c.moveToNext())add(StructuralStatsRow(c.getString(0),c.getInt(1),c.getInt(2),if(c.isNull(3))null else c.getDouble(3),if(c.isNull(4))null else c.getDouble(4),c.getInt(5),c.getInt(6)))}}
    }
    @Synchronized internal fun deployment(id:String):DeploymentView?=readableDatabase.rawQuery("SELECT d.stage,d.score,d.trial,d.samples,p.weights FROM adaptive_deployment d LEFT JOIN adaptive_quality p ON p.id=d.profile_id WHERE d.id=?",arrayOf(id)).use{c->if(c.moveToFirst())readDeployment(c)else null}
    private fun readDeployment(c:Cursor)=DeploymentView(DeploymentStage.valueOf(c.getString(0)),c.getDouble(1),c.getDouble(2),c.getInt(3),if(c.isNull(4))AdaptiveQuality.baseline else c.getString(4).split(",").map{it.toDouble()})
    @Synchronized internal fun adaptiveQuality(id:String):AdaptiveView?=readableDatabase.rawQuery("SELECT measured,weights,baseline,adjusted,training,validation,base_corr,trial_corr,accepted,reason FROM adaptive_quality WHERE id=? AND model IN (1,2)",arrayOf(id)).use{c->if(c.moveToFirst())readAdaptive(c).copy(deployment=deployment(id))else null}
    private fun readAdaptive(c:Cursor):AdaptiveView{
        fun d(i:Int)=if(c.isNull(i))null else c.getDouble(i)
        return AdaptiveView(c.getLong(0),c.getString(1).split(",").map{it.toDouble()},c.getDouble(2),c.getDouble(3),c.getInt(4),c.getInt(5),d(6),d(7),c.getInt(8)!=0,AdaptiveReason.valueOf(c.getString(9)))
    }
    @Synchronized internal fun adaptiveOverview():Map<String,AdaptiveView>{
        val out=linkedMapOf<String,AdaptiveView>()
        for(setup in Setup.entries)readableDatabase.rawQuery("SELECT a.measured,a.weights,a.baseline,a.adjusted,a.training,a.validation,a.base_corr,a.trial_corr,a.accepted,a.reason,a.id FROM adaptive_quality a JOIN forecast f ON f.id=a.id WHERE f.setup=? AND a.model=2 ORDER BY a.measured DESC,a.id DESC LIMIT 1",arrayOf(setup.name)).use{c->if(c.moveToFirst())out[setup.name]=readAdaptive(c).copy(deployment=deployment(c.getString(10)))}
        return out
    }
    @Synchronized internal fun adaptiveForward(since:Long):Map<String,AdaptiveForward>{
        val out=linkedMapOf<String,AdaptiveForward>()
        for(setup in Setup.entries){
            val rows=readableDatabase.rawQuery("SELECT a.baseline,a.adjusted,v.net_r FROM adaptive_quality a JOIN forecast f ON f.id=a.id JOIN current_virtual_result v ON v.id=a.id WHERE a.model=2 AND a.accepted=1 AND f.setup=? AND f.route='WORKING' AND v.mode='WORKING' AND a.measured>=? AND v.closed>a.measured ORDER BY v.closed DESC,v.seq DESC LIMIT 240",arrayOf(setup.name,since.toString())).use{c->buildList{while(c.moveToNext())add(Triple(c.getDouble(0),c.getDouble(1),c.getDouble(2)))}}
            if(rows.isNotEmpty())out[setup.name]=AdaptiveQuality.forward(rows)
        }
        return out
    }
    @Synchronized internal fun qualityContext(id:String,kind:String):ForecastQuality?=readableDatabase.rawQuery("SELECT measured,structure,higher,liquidity,impulse,entry,experience,sample,liquidity_detail,experience_detail FROM quality_context WHERE id=? AND kind=?",arrayOf(id,kind)).use{c->
        if(c.moveToFirst())ForecastQuality(c.getLong(0),(1..6).map{if(c.isNull(it))null else c.getDouble(it)},c.getInt(7),c.getString(8),c.getString(9))else null
    }
    @Synchronized internal fun quality(id:String):ForecastQuality?=readableDatabase.rawQuery("SELECT measured,structure,higher,liquidity,impulse,entry,experience,sample FROM forecast_quality WHERE id=? AND model IN (1,2)",arrayOf(id)).use{c->if(c.moveToFirst())ForecastQuality(c.getLong(0),(1..6).map{if(c.isNull(it))null else c.getDouble(it)},c.getInt(7))else null}
    // Descriptive history only. Model filtering here must never change the adaptive training queries.
    @Synchronized internal fun qualityStats(since:Long,group:String="setup",setup:Setup?=null,model:Int?=null):List<QualityStatsRow>{
        require(model==null||model==1||model==2)
        val key=when(group){"setup"->"f.setup";"asset"->"f.asset";"hour"->"strftime('%H',t.published/1000,'unixepoch')";"day"->"strftime('%Y-%m-%d',t.published/1000,'unixepoch')";else->error("Unknown group")}
        val cols=QualityComponent.entries.joinToString(","){"AVG(q."+it.column+"),COUNT(q."+it.column+")"}
        val weight=QualityComponent.entries.joinToString("+"){"CASE WHEN q."+it.column+" IS NOT NULL THEN "+it.weight+" ELSE 0 END"}
        val present=QualityComponent.entries.joinToString("+"){"CASE WHEN q."+it.column+" IS NOT NULL THEN 1 ELSE 0 END"}
        val weighted=QualityComponent.entries.joinToString("+"){"COALESCE(q."+it.column+",0.0)*"+it.weight}
        val partial="CASE WHEN q.score IS NULL AND ("+present+")>=3 AND ("+weight+")>=50 THEN ("+weighted+")/("+weight+") END"
        val modelClause=if(model==null)"q.model IN (1,2)" else "q.model="+model
        // Full tranches only, using the execution ledger, never forecast tracking hits or stop stage.
        val known="p.id IS NOT NULL AND p.status='CLOSED' AND p.remaining=0 AND p.hits BETWEEN 0 AND 3"
        val targetCols=(1..3).joinToString(","){i->
            val eligible="("+known+") AND (plan.id IS NULL OR plan.q"+i+">0)"
            "SUM(CASE WHEN "+eligible+" AND p.hits>="+i+" THEN 1 ELSE 0 END),SUM(CASE WHEN "+eligible+" THEN 1 ELSE 0 END)"
        }
        val args=mutableListOf(since.toString());if(setup!=null)args.add(setup.name)
        val query="SELECT "+key+",COUNT(*),SUM(CASE WHEN f.route='WORKING' THEN 1 ELSE 0 END),COUNT(q.id),AVG(q.score),COUNT(q.score),"+cols+
            ",COUNT(v.id),SUM(CASE WHEN v.net_r>0 THEN 1 ELSE 0 END),AVG(v.net_r),AVG("+partial+"),COUNT("+partial+"),AVG(CASE WHEN q.id IS NOT NULL THEN ("+weight+") END),"+
            "SUM(CASE WHEN q.model=1 THEN 1 ELSE 0 END),SUM(CASE WHEN q.model=2 THEN 1 ELSE 0 END),COUNT(cur.id), "+
            "SUM(CASE WHEN v.net_r<0 THEN 1 ELSE 0 END),SUM(CASE WHEN v.net_r=0 THEN 1 ELSE 0 END),"+
            "SUM(CASE WHEN "+known+" THEN 1 ELSE 0 END),"+targetCols+" "+
            "FROM forecast f JOIN tracking t ON f.id=t.id LEFT JOIN forecast_quality q ON q.id=f.id AND "+modelClause+
            " LEFT JOIN quality_context cur ON cur.id=q.id AND cur.kind='CURRENT' LEFT JOIN virtual_filter_result v ON v.id=f.id AND v.mode='WORKING' AND f.route='WORKING'"+
            " LEFT JOIN (SELECT id,status,remaining,hits FROM paper_position UNION ALL SELECT id,status,remaining,hits FROM shadow_position) p ON p.id=v.id LEFT JOIN virtual_target_plan plan ON plan.id=p.id WHERE t.published>=?"+
            (if(setup!=null)" AND f.setup=?" else "")+" GROUP BY "+key+" ORDER BY "+key
        return readableDatabase.rawQuery(query,args.toTypedArray()).use{c->buildList{while(c.moveToNext()){
            fun number(i:Int)=if(c.isNull(i))null else c.getDouble(i)
            add(QualityStatsRow(c.getString(0),c.getInt(1),c.getInt(2),c.getInt(3),number(4),c.getInt(5),(0..5).map{number(6+it*2)},(0..5).map{c.getInt(7+it*2)},c.getInt(18),c.getInt(19),number(20),number(21),c.getInt(22),number(23),c.getInt(24),c.getInt(25),c.getInt(26),c.getInt(27),c.getInt(28),c.getInt(29),(0..2).map{c.getInt(30+it*2)},(0..2).map{c.getInt(31+it*2)}))
        }}}
    }
    @Synchronized internal fun qualityMinimum(mode:String):Int=readQualityMinimum(readableDatabase,mode)
    @Synchronized internal fun setQualityMinimum(mode:String,minimum:Int){
        require(mode in setOf("VIRTUAL","LIVE")&&minimum in 0..100)
        check(writableDatabase.insertWithOnConflict("quality_entry_policy",null,ContentValues().apply{put("mode",mode);put("minimum",minimum)},SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
    }
    /** Batch presentation-only read: same effective score as the detailed quality panel. */
    @Synchronized internal fun compactQualities(ids:Set<String>):Map<String,CompactQuality>{
        if(ids.isEmpty())return emptyMap()
        val fields=QualityComponent.entries.joinToString(","){k->"CASE WHEN cur.id IS NULL THEN q."+k.column+" ELSE cur."+k.column+" END"}
        val sql="SELECT q.id,COALESCE(cur.measured,q.measured),"+fields+",CASE WHEN cur.id IS NULL THEN d.score ELSE x.effective END FROM forecast_quality q LEFT JOIN quality_context cur ON cur.id=q.id AND cur.kind='CURRENT' LEFT JOIN adaptive_deployment d ON d.id=q.id LEFT JOIN preentry_score x ON x.id=q.id AND x.measured=cur.measured WHERE q.model IN (1,2) AND q.id IN ("+ids.joinToString(","){"?"}+")"
        return readableDatabase.rawQuery(sql,ids.toTypedArray()).use{c->buildMap{
            while(c.moveToNext()){
                val q=ForecastQuality(c.getLong(1),(2..7).map{if(c.isNull(it))null else c.getDouble(it)})
                val full=q.score?.let{if(c.isNull(8))it else c.getDouble(8)}
                put(c.getString(0),CompactQuality(QualityEntryFilter.displayScore(full?:q.preliminaryScore),full==null))
            }
        }}
    }
    @Synchronized internal fun qualityDecision(id:String):EntryQualityDecision?=readQualityDecision(readableDatabase,id)
    @Synchronized internal fun liveAutoQualityAllows(id:String):Boolean{
        val db=readableDatabase;val minimum=readQualityMinimum(db,"LIVE");val decision=readQualityDecision(db,id)
        return if(decision==null)minimum==0 else decision.liveMinimum==minimum&&decision.liveAllowed
    }
    @Synchronized internal fun forecastReportCounts():ForecastReportCounts =
        readableDatabase.rawQuery("SELECT COUNT(*),SUM(CASE WHEN t.hits>=1 THEN 1 ELSE 0 END),SUM(CASE WHEN t.hits>=2 THEN 1 ELSE 0 END),SUM(CASE WHEN t.hits>=3 THEN 1 ELSE 0 END),SUM(CASE WHEN t.status='STOP' THEN 1 ELSE 0 END) FROM outcome o JOIN tracking t ON t.id=o.id WHERE t.status IN ('TARGETS','STOP')",null).use{c->
            check(c.moveToFirst());ForecastReportCounts(c.getInt(0),List(3){c.getInt(it+1)},c.getInt(4))
        }
    @Synchronized internal fun qualityCohorts():List<QualityCohort>{
        val group="CASE WHEN d.virtual_min=0 THEN 'OFF' WHEN d.score IS NULL THEN 'UNKNOWN' WHEN d.score>=d.virtual_min THEN 'PASS' ELSE 'CONTROL' END"
        val sql="SELECT d.virtual_min,"+group+" AS cohort,COUNT(*),COUNT(p.id),COUNT(s.id),COUNT(v.id),SUM(CASE WHEN v.net_r>0 THEN 1 ELSE 0 END),COALESCE(SUM(v.net_r),0),COALESCE(SUM(CASE WHEN v.id IS NOT NULL THEN p.realized ELSE 0 END),0),COALESCE(SUM(CASE WHEN v.id IS NOT NULL THEN s.realized ELSE 0 END),0),SUM(CASE WHEN v.id IS NOT NULL AND COALESCE(p.hits,s.hits)>=1 THEN 1 ELSE 0 END),SUM(CASE WHEN v.id IS NOT NULL AND COALESCE(p.hits,s.hits)>=2 THEN 1 ELSE 0 END),SUM(CASE WHEN v.id IS NOT NULL AND COALESCE(p.hits,s.hits)>=3 THEN 1 ELSE 0 END) FROM quality_entry_decision d JOIN forecast f ON f.id=d.id LEFT JOIN paper_position p ON p.id=d.id LEFT JOIN shadow_position s ON s.id=d.id LEFT JOIN virtual_filter_result v ON v.id=d.id AND v.mode='WORKING' WHERE f.route='WORKING' GROUP BY d.virtual_min,cohort ORDER BY d.virtual_min,cohort"
        return readableDatabase.rawQuery(sql,null).use{c->buildList{while(c.moveToNext())add(QualityCohort(c.getInt(0),c.getString(1),c.getInt(2),c.getInt(3),c.getInt(4),c.getInt(5),c.getInt(6),c.getDouble(7),c.getDouble(8),c.getDouble(9),List(3){c.getInt(10+it)}))}}
    }
    private class Tx(private val db: SQLiteDatabase) : TrackingTransaction, FilterPolicyTransaction, VirtualEvidenceTransaction, StatisticsTransaction, CapitalCycleTransaction {
        private fun Cursor.s(name: String) = getString(getColumnIndexOrThrow(name))
        private fun Cursor.l(name: String) = getLong(getColumnIndexOrThrow(name))
        private fun Cursor.d(name: String) = getDouble(getColumnIndexOrThrow(name))
        private fun Cursor.readForecast(): StoredForecast {
            val key = SignalKey(s("asset"), l("tf"), Setup.valueOf(s("setup")), Phase.valueOf(s("phase")), Side.valueOf(s("side")), s("version"))
            return StoredForecast(Candidate(s("id"), key, l("created"), d("entry"), d("stop"), listOf(d("tp1"),d("tp2"),d("tp3"))), OutcomeMode.valueOf(s("route")))
        }
        override fun hasExecutionPair(id:String)=db.rawQuery("SELECT 1 FROM execution_pair WHERE id=?",arrayOf(id)).use{it.moveToFirst()}
        override fun saveExecutionPair(pair:ExecutionPair){
            val value=ContentValues().apply{
                put("id",pair.base.id);put("variant",pair.variant);put("opened",pair.left.openedAt);put("state",pair.state);put("budget",pair.budget)
                put("payload",PairCodec.encode(pair));put("checked",0L);put("reason",if(pair.state=="UNVERIFIED")"Неполное исполнение / истёк горизонт" else "")
            }
            check(db.insertWithOnConflict("execution_pair",null,value,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        }
        override fun invalidateExecutionPairs(now:Long,asset:String?){
            val where=if(asset==null)"" else " AND id IN (SELECT id FROM forecast WHERE asset=?)"
            db.execSQL("UPDATE execution_pair SET state='UNVERIFIED',checked=?,reason='Разрыв потока / перезапуск' WHERE state='OPEN'"+where,if(asset==null)arrayOf<Any>(now)else arrayOf<Any>(now,asset))
        }
        override fun saveStopTrial(f:TrackedForecast){
            val values=ContentValues().apply{put("id",f.candidate.id);put("stop",f.candidate.invalidation);put("status",f.status.name);put("entered",f.enteredAt);put("actual_entry",f.entry);put("hits",f.hits);put("ended",f.endedAt);put("net_r",f.netR)}
            check(db.insertWithOnConflict("stop_trial",null,values,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        }
        override fun invalidateStopTrials(now:Long,asset:String?){
            val where=if(asset==null)"" else " AND id IN (SELECT id FROM forecast WHERE asset=?)"
            db.execSQL("UPDATE stop_trial SET status='UNVERIFIED', ended=MAX(?,COALESCE(entered,0),(SELECT published FROM tracking WHERE tracking.id=stop_trial.id)) WHERE status IN ('WAITING','ACTIVE')"+where,if(asset==null)arrayOf<Any>(now)else arrayOf<Any>(now,asset))
        }
        override fun saveStructural(f:TrackedForecast){
            val c=f.candidate
            val values=ContentValues().apply{
                put("id",c.id);put("tp1",c.targets[0]);put("tp2",c.targets[1]);put("tp3",c.targets[2]);put("status",f.status.name);put("entered",f.enteredAt);put("actual_entry",f.entry);put("hits",f.hits);put("ended",f.endedAt);put("net_r",f.netR)
            }
            check(db.insertWithOnConflict("structural_trial",null,values,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        }
        override fun invalidateStructural(now:Long,asset:String?){
            val where=if(asset==null)"" else " AND id IN (SELECT id FROM forecast WHERE asset=?)"
            db.execSQL("UPDATE structural_trial SET status='UNVERIFIED', ended=MAX(?,COALESCE(entered,0),(SELECT published FROM tracking WHERE tracking.id=structural_trial.id)) WHERE status IN ('WAITING','ACTIVE')"+where,if(asset==null)arrayOf<Any>(now)else arrayOf<Any>(now,asset))
        }
        override fun qualityExperience(key:SignalKey,before:Long):List<WeightedExperience>{
            // Keep the execution filter's exact-key gate separate from analytical experience.
            val sql="SELECT o.*, CASE WHEN f.asset=? AND f.setup=? AND f.phase=? AND f.side=? THEN 1.0 WHEN f.asset=? AND f.setup=? THEN 0.8 WHEN f.setup=? THEN 0.6 ELSE 0.3 END AS relevance FROM current_virtual_result o JOIN forecast f ON f.id=o.id WHERE f.tf=? AND f.version=? AND f.route='WORKING' AND o.mode='WORKING' AND o.closed<? ORDER BY relevance DESC,o.closed DESC,o.seq DESC LIMIT 100"
            val args=arrayOf(key.asset,key.setup.name,key.phase.name,key.side.name,key.asset,key.setup.name,key.setup.name,key.timeframeMs.toString(),key.version,before.toString())
            return db.rawQuery(sql,args).use{c->buildList{while(c.moveToNext())add(WeightedExperience(c.readOutcome(),c.getDouble(c.getColumnIndexOrThrow("relevance"))))}}
        }
        private fun saveContext(id:String,kind:String,value:ForecastQuality){
            val row=ContentValues().apply{
                put("id",id);put("kind",kind);put("measured",value.measured);put("sample",value.sample)
                QualityComponent.entries.forEachIndexed{i,k->value.parts[i]?.let{put(k.column,it)}?:putNull(k.column)}
                put("liquidity_detail",value.liquidityDetail);put("experience_detail",value.experienceDetail)
            }
            if(kind=="INITIAL")db.insertOrThrow("quality_context",null,row)
            else check(db.insertWithOnConflict("quality_context",null,row,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        }
        override fun saveCurrentQuality(id:String,value:ForecastQuality){
            if(tracked(id)?.status!=ForecastStatus.WAITING)return
            if(!db.rawQuery("SELECT 1 FROM forecast_quality WHERE id=?",arrayOf(id)).use{it.moveToFirst()})return
            val previous=db.rawQuery("SELECT MAX(measured) FROM quality_context WHERE id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
            if(value.measured>previous){
                saveContext(id,"CURRENT",value)
                // Keep the latest complete refresh even if a later refresh loses a component.
                // Existing CURRENT rows remain archive evidence, not silently reclassified.
                val compatible=db.rawQuery("SELECT 1 FROM forecast_quality WHERE id=? AND model=?",arrayOf(id,ForecastQuality.MODEL.toString())).use{it.moveToFirst()}
                if(compatible&&value.score!=null){
                    saveContext(id,"PRE_ENTRY_FULL",value)
                    // A score is recorded when observed, never retroactively using later weights.
                    db.delete("preentry_score","id=?",arrayOf(id))
                    val f=forecast(id)
                    val k=f?.candidate?.key
                    if(k!=null&&f?.route==OutcomeMode.WORKING){
                        val p=readPreEntryProfile(db,k.setup.name,k.timeframeMs,k.version)
                        if(p!=null&&p.created<value.measured&&p.reviewed<=value.measured&&p.stage in setOf(DeploymentStage.PENDING,DeploymentStage.ACTIVE)&&PreEntryDeployment.validWeights(p.weights)){
                            val baseline=checkNotNull(value.score)
                            val trial=AdaptiveQuality.score(value.parts.filterNotNull(),p.weights)
                            db.insertOrThrow("preentry_score",null,ContentValues().apply{
                                put("id",id);put("measured",value.measured);put("profile_created",p.created);put("stage",p.stage.name)
                                put("baseline",baseline);put("trial",trial);put("effective",if(p.stage==DeploymentStage.ACTIVE)trial else baseline)
                            })
                        }
                    }
                }
            }
        }
        override fun saveQuality(id:String,value:ForecastQuality){
            db.insertOrThrow("forecast_quality",null,ContentValues().apply{
                put("id",id);put("measured",value.measured);put("model",ForecastQuality.MODEL);put("sample",value.sample)
                QualityComponent.entries.forEachIndexed{i,k->value.parts[i]?.let{put(k.column,it)}?:putNull(k.column)}
                value.score?.let{put("score",it)}?:putNull("score")
            })
            saveContext(id,"INITIAL",value)
            val baseline=value.score?:return
            val key=forecast(id)?.candidate?.key?:return
            // Complete, closed WORKING VIRTUAL samples only, from the same strategy/version.
            val rows=db.rawQuery("SELECT q.measured,v.closed,q.structure,q.higher,q.liquidity,q.impulse,q.entry,q.experience,v.net_r FROM forecast_quality q JOIN forecast f ON f.id=q.id JOIN current_virtual_result v ON v.id=q.id WHERE q.model=2 AND q.score IS NOT NULL AND f.setup=? AND f.version=? AND f.tf=? AND f.route=\'WORKING\' AND v.mode=\'WORKING\' AND q.measured<? AND v.closed<? ORDER BY q.measured DESC,q.id DESC LIMIT 240",arrayOf(key.setup.name,key.version,key.timeframeMs.toString(),value.measured.toString(),value.measured.toString())).use{c->buildList{while(c.moveToNext()){
                val x=AdaptiveSample(c.getLong(0),c.getLong(1),(2..7).map{c.getDouble(it)},c.getDouble(8));if(x.valid)add(x)
            }}}
            val fit=AdaptiveQuality.fit(rows,value.measured)
            val adjusted=AdaptiveQuality.score(value.parts.filterNotNull(),fit.weights)
            db.insertOrThrow("adaptive_quality",null,ContentValues().apply{
                put("id",id);put("model",AdaptiveQuality.MODEL);put("measured",value.measured);put("weights",fit.weights.joinToString(","));put("baseline",baseline);put("adjusted",adjusted);put("training",fit.training);put("validation",fit.validation)
                fit.baselineCorrelation?.let{put("base_corr",it)}?:putNull("base_corr");fit.trialCorrelation?.let{put("trial_corr",it)}?:putNull("trial_corr");put("accepted",if(fit.accepted)1 else 0);put("reason",fit.reason.name)
            })
            saveDeployment(id,key,value,fit,baseline)
        }
        private fun saveDeployment(id:String,key:SignalKey,value:ForecastQuality,fit:AdaptiveFit,baseline:Double){
            // One frozen profile per strategy/timeframe/version; all evaluation is from past verified VIRTUAL outcomes.
            val prior=db.rawQuery("SELECT d.profile_id,d.stage FROM adaptive_deployment d JOIN forecast f ON f.id=d.id JOIN adaptive_quality a ON a.id=d.id WHERE a.model=2 AND EXISTS(SELECT 1 FROM execution_epoch ep WHERE ep.id=d.id AND ep.version=3) AND f.setup=? AND f.tf=? AND f.version=? AND a.measured<? ORDER BY a.measured DESC,a.id DESC LIMIT 1",arrayOf(key.setup.name,key.timeframeMs.toString(),key.version,value.measured.toString())).use{c->
                if(c.moveToFirst()&&!c.isNull(0)&&c.getString(1)!=DeploymentStage.REJECTED.name)c.getString(0)else null
            }
            val profile=prior?:id.takeIf{fit.accepted}
            val weights=if(profile==null)AdaptiveQuality.baseline else if(profile==id)fit.weights else db.rawQuery("SELECT weights FROM adaptive_quality WHERE id=?",arrayOf(profile)).use{c->check(c.moveToFirst());c.getString(0).split(",").map{it.toDouble()}}
            val trial=AdaptiveQuality.score(value.parts.filterNotNull(),weights)
            val rows=if(profile==null)emptyList() else db.rawQuery("SELECT a.baseline,d.trial,v.net_r FROM adaptive_deployment d JOIN adaptive_quality a ON a.id=d.id JOIN forecast f ON f.id=d.id JOIN current_virtual_result v ON v.id=d.id WHERE d.profile_id=? AND f.route='WORKING' AND v.mode='WORKING' AND v.closed>a.measured AND v.closed<? AND a.measured<? ORDER BY v.closed DESC,v.seq DESC LIMIT 60",arrayOf(profile,value.measured.toString(),value.measured.toString())).use{c->buildList{while(c.moveToNext())add(Triple(c.getDouble(0),c.getDouble(1),c.getDouble(2)))}}.asReversed()
            val decision=if(profile==null)DeploymentDecision(DeploymentStage.BASELINE,0)else AdaptiveDeployment.evaluate(rows)
            val effective=if(decision.stage==DeploymentStage.ACTIVE)trial else baseline
            db.insertOrThrow("adaptive_deployment",null,ContentValues().apply{
                put("id",id);put("profile_id",profile);put("stage",decision.stage.name);put("score",effective);put("trial",trial);put("samples",decision.samples)
            })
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
        override val separateGateEvidence=true
        override fun gateOutcomes(key:SignalKey):List<Outcome> = db.rawQuery("SELECT o.* FROM current_virtual_result o JOIN forecast f ON f.id=o.id WHERE f.asset=? AND f.tf=? AND f.setup=? AND f.phase=? AND f.side=? AND f.version=? ORDER BY o.seq",arrayOf(key.asset,key.timeframeMs.toString(),key.setup.name,key.phase.name,key.side.name,key.version)).use{c->buildList{while(c.moveToNext())add(c.readOutcome())}}
        private fun recordVirtual(p:PaperPosition,route:OutcomeMode){
            val state=fundingState(p.id)
            if(state!="VERIFIED")return
            val f=forecast(p.id)?:return
            if(f.route!=route)return
            val o=VirtualEvidence.result(p,f)?:return
            // Same transaction as the position close. Unique forecast ID prevents double counting.
            db.insertWithOnConflict("virtual_filter_result",null,ContentValues().apply{put("id",o.id);put("closed",maxOf(o.time,System.currentTimeMillis(),lastGateTime()));put("net_r",o.netR);put("mode",o.mode.name)},SQLiteDatabase.CONFLICT_IGNORE)
        }
        private fun lastGateTime()=db.rawQuery("SELECT COALESCE(MAX(closed),0) FROM virtual_filter_result",null).use{it.moveToFirst();it.getLong(0)}
        private fun fundingState(id:String)=db.rawQuery("SELECT state FROM virtual_funding_state WHERE id=?",arrayOf(id)).use{if(it.moveToFirst())it.getString(0)else null}
        private fun startJournal(p:PaperPosition){
            if(!BookExecution.usesBook(p.id)||p.status!=PaperStatus.OPEN||p.remaining!=p.quantity||p.hits!=0)return
            db.insertOrThrow("virtual_funding_state",null,ContentValues().apply{put("id",p.id);put("state","OPEN")})
            appendVirtualFill(p.id,VirtualFill(p.openedAt,"ENTRY",p.quantity,p.entry,p.fees))
        }
        override fun appendVirtualFill(id:String,fill:VirtualFill){
            if(fundingState(id)!="OPEN")return
            db.insertOrThrow("virtual_fill",null,ContentValues().apply{put("id",id);put("time",fill.time);put("kind",fill.kind);put("qty",fill.quantity);put("price",fill.price);put("fee",fill.fee)})
        }
        private fun finishJournal(p:PaperPosition){
            if(p.status==PaperStatus.CLOSED&&fundingState(p.id)=="OPEN")
                db.update("virtual_funding_state",ContentValues().apply{put("state","PENDING");put("reason","Ожидание опубликованной истории funding")},"id=?",arrayOf(p.id))
        }
        private fun fills(id:String)=db.rawQuery("SELECT time,kind,qty,price,fee FROM virtual_fill WHERE id=? ORDER BY seq",arrayOf(id)).use{c->buildList{while(c.moveToNext())add(VirtualFill(c.getLong(0),c.getString(1),c.getDouble(2),c.getDouble(3),c.getDouble(4)))}}
        private fun charges(id:String)=db.rawQuery("SELECT time,rate,mark,qty,amount FROM virtual_funding_charge WHERE id=? ORDER BY time",arrayOf(id)).use{c->buildList{while(c.moveToNext())add(VirtualFundingCharge(c.getLong(0),c.getDouble(1),c.getDouble(2),c.getDouble(3),c.getDouble(4)))}}
        override fun executionHistory(id:String):VirtualExecutionHistory?=db.rawQuery("SELECT state,reason,net FROM virtual_funding_state WHERE id=?",arrayOf(id)).use{c->
            if(!c.moveToFirst())null else VirtualExecutionHistory(c.getString(0),c.getString(1),if(c.isNull(2))null else c.getDouble(2),fills(id),charges(id))
        }
        private fun positionFor(id:String,route:OutcomeMode)=if(route==OutcomeMode.WORKING)paperPosition(id)?:shadowPosition(id)else shadowPosition(id)
        fun nextFundingJob(now:Long):VirtualFundingJob?{
            val id=db.rawQuery("SELECT s.id FROM virtual_funding_state s WHERE s.state='PENDING' AND s.checked<=? ORDER BY s.checked,s.id LIMIT 1",arrayOf((now-60_000).toString())).use{if(it.moveToFirst())it.getString(0)else null}?:return null
            val f=checkNotNull(forecast(id));val p=checkNotNull(positionFor(id,f.route))
            return VirtualFundingJob(p,f.route,fills(id))
        }
        private fun sameJob(job:VirtualFundingJob)=fundingState(job.position.id)=="PENDING"&&positionFor(job.position.id,job.route)==job.position&&fills(job.position.id)==job.fills&&forecast(job.position.id)?.route==job.route
        fun fundingFailure(job:VirtualFundingJob,now:Long,reason:String,terminal:Boolean){
            if(sameJob(job))db.update("virtual_funding_state",ContentValues().apply{put("checked",now);put("reason",reason.take(200));if(terminal)put("state","UNVERIFIED")},"id=?",arrayOf(job.position.id))
        }
        fun settleFunding(job:VirtualFundingJob,rates:List<FundingRateRow>,now:Long){
            if(!sameJob(job))return
            val p=job.position
            val calculated=try{VirtualFundingMath.calculate(p,job.fills,rates)}catch(e:UnverifiedFundingException){
                fundingFailure(job,now,e.message?:"Funding не подтверждён",true)
                return
            }
            val net=calculated.sumOf{it.amount}
            check(net.isFinite()&&(p.realized+net).isFinite())
            calculated.forEach{r->db.insertOrThrow("virtual_funding_charge",null,ContentValues().apply{put("id",p.id);put("time",r.time);put("rate",r.rate);put("mark",r.mark);put("qty",r.quantity);put("amount",r.amount)})}
            val table=if(job.route==OutcomeMode.WORKING&&paperPosition(p.id)!=null)"paper_position"else "shadow_position"
            check(db.update(table,ContentValues().apply{put("realized",p.realized+net)},"id=? AND status='CLOSED'",arrayOf(p.id))==1)
            check(db.update("virtual_funding_state",ContentValues().apply{put("state","VERIFIED");put("net",net);put("checked",now);put("reason","")}, "id=? AND state='PENDING'",arrayOf(p.id))==1)
            recordVirtual(p.copy(realized=p.realized+net),job.route)
        }
        private fun Cursor.optionalLong(name: String): Long? = getColumnIndexOrThrow(name).let { if(isNull(it)) null else getLong(it) }
        private fun Cursor.optionalDouble(name: String): Double? = getColumnIndexOrThrow(name).let { if(isNull(it)) null else getDouble(it) }
        private fun Cursor.readTracked(): TrackedForecast = TrackedForecast(readForecast(),l("published"),ForecastStatus.valueOf(s("status")),optionalLong("entered"),optionalDouble("actual_entry"),l("hits").toInt(),optionalLong("ended"),optionalDouble("exit"),optionalDouble("net_r"))
        private val selectTracked="SELECT f.*,t.published,t.status,t.entered,t.actual_entry,t.hits,t.ended,t.exit,t.net_r FROM tracking t JOIN forecast f ON f.id=t.id"
        override fun tracked(id: String): TrackedForecast? = db.rawQuery("$selectTracked WHERE t.id=?",arrayOf(id)).use { if(it.moveToFirst()) it.readTracked() else null }
        override fun openTracked(): List<TrackedForecast> = db.rawQuery("$selectTracked WHERE t.status IN ('WAITING','ACTIVE')",null).use { c -> buildList { while(c.moveToNext()) add(c.readTracked()) } }
        override fun listTracked(workingOnly: Boolean,limit: Int): List<TrackedForecast> = db.rawQuery(selectTracked+(if(workingOnly) " WHERE f.route='WORKING'" else "")+" ORDER BY t.published DESC LIMIT ?",arrayOf(limit.toString())).use { c -> buildList { while(c.moveToNext()) add(c.readTracked()) } }
        override fun entryQuality(id:String):EntryQualityDecision?=readQualityDecision(db,id)
        override fun virtualQualityPolicyMatches(id:String):Boolean=entryQuality(id)?.let{it.virtualMinimum==readQualityMinimum(db,"VIRTUAL")}?:true
        override fun freezeEntryQuality(f:TrackedForecast){
            val id=f.candidate.id;val entered=f.enteredAt?:return
            if(f.stored.route!=OutcomeMode.WORKING||entryQuality(id)!=null)return
            val reading=db.rawQuery("SELECT c.kind,c.measured,c.structure,c.higher,c.liquidity,c.impulse,c.entry,c.experience FROM quality_context c JOIN forecast_quality q ON q.id=c.id WHERE c.id=? AND q.model=? AND c.kind IN ('INITIAL','CURRENT') AND c.measured<=? ORDER BY c.measured DESC LIMIT 1",arrayOf(id,ForecastQuality.MODEL.toString(),entered.toString())).use{c->
                if(!c.moveToFirst())null else c.getString(0) to ForecastQuality(c.getLong(1),(2..7).map{if(c.isNull(it))null else c.getDouble(it)})
            }
            val full=reading?.second?.score
            val effective=if(full==null)null else if(reading!!.first=="CURRENT"){
                db.rawQuery("SELECT effective FROM preentry_score WHERE id=? AND measured=?",arrayOf(id,reading.second.measured.toString())).use{if(it.moveToFirst())it.getDouble(0)else full}
            }else db.rawQuery("SELECT score FROM adaptive_deployment WHERE id=?",arrayOf(id)).use{if(it.moveToFirst())it.getDouble(0)else full}
            val decision=EntryQualityDecision(QualityEntryFilter.displayScore(effective),reading?.second?.measured,readQualityMinimum(db,"VIRTUAL"),readQualityMinimum(db,"LIVE"))
            db.insertOrThrow("quality_entry_decision",null,ContentValues().apply{put("id",id);put("score",decision.score);put("measured",decision.measured);put("virtual_min",decision.virtualMinimum);put("live_min",decision.liveMinimum)})
        }
        override fun saveVirtualEntry(id:String,result:VirtualEntryResult){
            val values=ContentValues().apply{put("id",id);put("result",result.name)}
            db.insertWithOnConflict("virtual_entry_audit",null,values,SQLiteDatabase.CONFLICT_IGNORE)
            // Only pending retries are mutable. Preserve every terminal audit.
            if(result!=VirtualEntryResult.WAITING_RETRY)
                db.update("virtual_entry_audit",ContentValues().apply{put("result",result.name)},"id=? AND result=?",arrayOf(id,VirtualEntryResult.WAITING_RETRY.name))
        }
        override fun virtualEntry(id:String):VirtualEntryResult?=db.rawQuery("SELECT result FROM virtual_entry_audit WHERE id=?",arrayOf(id)).use{c->if(c.moveToFirst())VirtualEntryResult.valueOf(c.getString(0))else null}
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
        private fun targetPlan(id:String):Pair<List<Double>,Int>?=db.rawQuery("SELECT q1,q2,q3,stage FROM virtual_target_plan WHERE id=?",arrayOf(id)).use{c->
            if(!c.moveToFirst())null else listOf(c.getDouble(0),c.getDouble(1),c.getDouble(2)).takeWhile{it>0} to c.getInt(3)
        }
        private fun saveTargetPlan(p:PaperPosition){
            val plan=p.targetPlan?:return
            require(plan.size in 1..3&&plan.all{it.isFinite()&&it>0}&&kotlin.math.abs(plan.sum()-p.quantity)<=p.quantity*1e-9&&p.protectionStage in 0..2)
            val old=targetPlan(p.id)
            if(old!=null){
                check(old.first==plan&&p.protectionStage>=old.second){"Изменение фиксированного плана TP или ослабление защиты"}
                if(p.protectionStage!=old.second)db.update("virtual_target_plan",ContentValues().apply{put("stage",p.protectionStage)},"id=?",arrayOf(p.id))
            }else db.insertOrThrow("virtual_target_plan",null,ContentValues().apply{put("id",p.id);put("q1",plan[0]);put("q2",plan.getOrElse(1){0.0});put("q3",plan.getOrElse(2){0.0});put("stage",p.protectionStage)})
        }
        private fun Cursor.readPaper():PaperPosition {
            val plan=targetPlan(s("id"))
            return PaperPosition(s("id"),s("asset"),Side.valueOf(s("side")),l("opened"),d("entry"),d("qty"),d("fee_rate"),l("hits").toInt(),d("remaining"),d("realized"),d("fees"),PaperStatus.valueOf(s("status")),optionalLong("ended"),optionalDouble("exit"),l("break_even")!=0L,getString(getColumnIndexOrThrow("close_reason")),l("leverage").toInt(),plan?.first,plan?.second?:0)
        }
        override fun paperPosition(id: String) = db.rawQuery("SELECT * FROM paper_position WHERE id=?",arrayOf(id)).use { if(it.moveToFirst()) it.readPaper() else null }
        private fun paperValues(p:PaperPosition)=ContentValues().apply { put("id",p.id); put("asset",p.asset); put("side",p.side.name); put("opened",p.openedAt); put("entry",p.entry); put("qty",p.quantity); put("fee_rate",p.feeRate); put("hits",p.hits); put("remaining",p.remaining); put("realized",p.realized); put("fees",p.fees); put("status",p.status.name); put("ended",p.endedAt); put("exit",p.exit); put("break_even",if(p.breakEven)1 else 0); put("close_reason",p.closeReason); put("leverage",p.leverage) }
        override fun savePaperPosition(p:PaperPosition){
            val old=paperPosition(p.id)
            val v=paperValues(p)
            if(db.update("paper_position",v,"id=?",arrayOf(p.id))==0) { v.put("account_id",accountId()); db.insertOrThrow("paper_position",null,v);startJournal(p) }
            saveTargetPlan(p)
            finishJournal(p)
            recordVirtual(p,OutcomeMode.WORKING)
            if(old!=null){
                fun event(key:String,message:String){
                    db.insertWithOnConflict("monitor_event",null,ContentValues().apply{
                        put("event_key",p.id+":"+key);put("forecast_id",p.id);put("asset",p.asset);put("kind","TRADE")
                        put("happened",System.currentTimeMillis());put("message",message)
                    },SQLiteDatabase.CONFLICT_IGNORE)
                }
                for(i in old.hits+1..p.hits)if(i in 1..3)event("PAPER_TP"+i,"Виртуальная цель TP"+i+" исполнена")
                if(p.stopStage>old.stopStage)event("PAPER_SL_MOVE"+p.stopStage,"Виртуальный SL: "+(if(p.stopStage>=2)"уровень TP1" else "безубыток"))
                if(p.status==PaperStatus.CLOSED&&old.status!=PaperStatus.CLOSED&&p.closeReason in setOf("STOP","BREAK_EVEN","TRAIL_TP1","MODEL_LIQUIDATION"))
                    event("PAPER_SL","Виртуальное закрытие по защите · "+p.closeReason)
            }
        }
        override fun shadowPosition(id:String)=db.rawQuery("SELECT * FROM shadow_position WHERE id=?",arrayOf(id)).use{if(it.moveToFirst())it.readPaper() else null}
        override fun shadowPositions():List<PaperPosition> = db.rawQuery("SELECT * FROM shadow_position WHERE status!=\'CLOSED\' ORDER BY opened,id",null).use{c->buildList{while(c.moveToNext())add(c.readPaper())}}
        override fun saveShadowPosition(p:PaperPosition){
            val route=checkNotNull(forecast(p.id)).route
            require(route==OutcomeMode.SHADOW||entryQuality(p.id)?.virtualAllowed==false)
            val v=paperValues(p)
            if(db.update("shadow_position",v,"id=?",arrayOf(p.id))==0){db.insertOrThrow("shadow_position",null,v);startJournal(p)}
            saveTargetPlan(p)
            finishJournal(p)
            recordVirtual(p,route)
        }
        private fun accountId():Long = db.rawQuery("SELECT MAX(id) FROM virtual_account",null).use { it.moveToFirst(); it.getLong(0) }
        private fun initial(id:Long):Double = db.rawQuery("SELECT initial FROM virtual_account WHERE id=?",arrayOf(id.toString())).use { check(it.moveToFirst()); it.getDouble(0) }
        private fun deposits(id:Long):Double = db.rawQuery("SELECT COALESCE(SUM(amount),0) FROM virtual_deposit WHERE account_id=?",arrayOf(id.toString())).use { it.moveToFirst(); it.getDouble(0) }
        private fun withdrawn(id:Long):Double=db.rawQuery("SELECT COALESCE(SUM(amount),0) FROM virtual_withdrawal WHERE account_id=?",arrayOf(id.toString())).use{it.moveToFirst();it.getDouble(0)}
        private fun closedProfit(id:Long):Double=db.rawQuery("SELECT COALESCE(SUM(realized),0) FROM paper_position WHERE account_id=? AND status='CLOSED'",arrayOf(id.toString())).use{it.moveToFirst();it.getDouble(0)}
        private fun walletSettled(id:Long):Boolean=db.rawQuery("SELECT 1 FROM paper_position p LEFT JOIN virtual_funding_state s ON s.id=p.id WHERE p.account_id=? AND (p.status!='CLOSED' OR s.state IN ('PENDING','UNVERIFIED','OPEN')) LIMIT 1",arrayOf(id.toString())).use{!it.moveToFirst()}
        private fun manualWithdrawalReady(id:Long):Boolean=db.rawQuery("SELECT 1 FROM paper_position p LEFT JOIN virtual_funding_state s ON s.id=p.id WHERE p.account_id=? AND (p.status!='CLOSED' OR s.state IN ('PENDING','OPEN')) LIMIT 1",arrayOf(id.toString())).use{!it.moveToFirst()}
        override fun capitalCycle():CapitalCycle {
            val id=accountId();val dep=deposits(id);val net=closedProfit(id);val total=withdrawn(id);val settled=walletSettled(id)
            val number=db.rawQuery("SELECT COUNT(*) FROM virtual_withdrawal WHERE account_id=?",arrayOf(id.toString())).use{it.moveToFirst();it.getLong(0)+1}
            return db.rawQuery("SELECT balance_after,deposits_before,net_before FROM virtual_withdrawal WHERE account_id=? ORDER BY id DESC LIMIT 1",arrayOf(id.toString())).use{
                if(it.moveToFirst())CapitalCycle(number,it.getDouble(0),dep-it.getDouble(1),net-it.getDouble(2),total,settled)
                else CapitalCycle(number,initial(id),dep,net,total,settled)
            }
        }
        override fun autoWithdrawal():AutoWithdrawal=db.rawQuery("SELECT enabled,threshold,amount FROM virtual_auto_withdrawal WHERE account_id=?",arrayOf(accountId().toString())).use{if(it.moveToFirst())AutoWithdrawal(it.getInt(0)!=0,it.getDouble(1),it.getDouble(2))else AutoWithdrawal()}
        override fun configureAutoWithdrawal(value:AutoWithdrawal){
            check(db.insertWithOnConflict("virtual_auto_withdrawal",null,ContentValues().apply{put("account_id",accountId());put("enabled",if(value.enabled)1 else 0);put("threshold",value.threshold);put("amount",value.amount)},SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        }
        override fun withdrawVirtualFunds(amount:Double,automatic:Boolean){
            require(validVirtualAmount(amount)){"Некорректная сумма"}
            val id=accountId();val a=paperAccount()
            require(if(automatic)walletSettled(id)else manualWithdrawalReady(id)){"Дождитесь закрытия позиций и завершения текущей сверки funding"}
            require(a.available.isFinite()&&amount<=a.available){"Недостаточно свободных средств"}
            db.insertOrThrow("virtual_withdrawal",null,ContentValues().apply{put("account_id",id);put("amount",amount);put("created",System.currentTimeMillis());put("net_before",closedProfit(id));put("balance_after",a.balance-amount);put("deposits_before",deposits(id));put("automatic",if(automatic)1 else 0)})
        }
        override fun tryAutoWithdrawal():Boolean{
            val policy=autoWithdrawal()
            if(!policy.enabled)return false
            val c=capitalCycle();val a=paperAccount()
            if(!c.settled||!c.net.isFinite()||c.net<policy.threshold||c.net<policy.amount||!a.available.isFinite()||a.available<policy.amount)return false
            withdrawVirtualFunds(policy.amount,true)
            return true
        }
        override fun paperAccount(): PaperAccount {
            val id=accountId(); val initial=initial(id); val deposits=deposits(id)
            return db.rawQuery("SELECT COALESCE(SUM(realized),0), COALESCE(SUM(entry*remaining/leverage),0), COALESCE(SUM(CASE WHEN status='OPEN' THEN 1 ELSE 0 END),0), COALESCE(SUM(CASE WHEN status='UNVERIFIED' THEN 1 ELSE 0 END),0), COALESCE(SUM(CASE WHEN status='CLOSED' THEN 1 ELSE 0 END),0), COALESCE(SUM(fees),0) FROM paper_position WHERE account_id=?",arrayOf(id.toString())).use { it.moveToFirst(); PaperAccount(initial+deposits-withdrawn(id)+it.getDouble(0),it.getDouble(1),it.getInt(2),it.getInt(3),it.getInt(4),it.getDouble(5),initial,deposits,id) }
        }
        override fun addVirtualFunds(amount:Double) {
            require(validVirtualAmount(amount))
            db.insertOrThrow("virtual_deposit",null,ContentValues().apply { put("account_id",accountId()); put("amount",amount); put("created",System.currentTimeMillis()) })
        }
        override fun newVirtualAccount(amount:Double) {
            require(validVirtualAmount(amount)); val a=paperAccount(); require(a.open==0 && a.uncertain==0)
            db.insertOrThrow("virtual_account",null,ContentValues().apply { put("initial",amount); put("created",System.currentTimeMillis()) })
        }
        override fun archivedAccounts():List<ArchivedAccount> {
            val current=accountId()
            return db.rawQuery("SELECT id,initial FROM virtual_account WHERE id<? ORDER BY id DESC LIMIT 50",arrayOf(current.toString())).use { c -> buildList {
                while(c.moveToNext()) {
                    val id=c.getLong(0); val start=c.getDouble(1); val dep=deposits(id)
                    db.rawQuery("SELECT COALESCE(SUM(realized),0),COUNT(*) FROM paper_position WHERE account_id=? AND status='CLOSED'",arrayOf(id.toString())).use { p -> p.moveToFirst(); add(ArchivedAccount(id,start,dep,p.getDouble(0),p.getInt(1))) }
                }
            } }
        }
        override fun paperAssetBusy(asset: String) = db.rawQuery("SELECT 1 FROM paper_position WHERE account_id=? AND asset=? AND status!='CLOSED' LIMIT 1",arrayOf(accountId().toString(),asset)).use { it.moveToFirst() }
        override fun activePaperPositions(asset:String?):List<PaperPosition> {
            val args=if(asset==null)arrayOf(accountId().toString()) else arrayOf(accountId().toString(),asset)
            return db.rawQuery("SELECT * FROM paper_position WHERE account_id=? AND status!='CLOSED'"+(if(asset==null)"" else " AND asset=?")+" ORDER BY opened,id",args).use{c->buildList{while(c.moveToNext())add(c.readPaper())}}
        }
        override fun paperPositions(limit: Int) = db.rawQuery("SELECT * FROM paper_position WHERE account_id=? ORDER BY CASE WHEN status='CLOSED' THEN 1 ELSE 0 END,opened DESC LIMIT ?",arrayOf(accountId().toString(),limit.toString())).use { c -> buildList { while(c.moveToNext()) add(c.readPaper()) } }
        override fun paperEnabled() = db.rawQuery("SELECT enabled FROM paper_config WHERE id=1",null).use { !it.moveToFirst() || it.getInt(0)!=0 }
        override fun setPaperEnabled(enabled: Boolean) { check(db.insertWithOnConflict("paper_config",null,ContentValues().apply { put("id",1); put("enabled",if(enabled) 1 else 0) },SQLiteDatabase.CONFLICT_REPLACE)!=-1L) }
        override fun riskPolicy(): RiskPolicy = db.rawQuery("SELECT * FROM risk_policy WHERE id=1",null).use { c -> if(!c.moveToFirst()) RiskPolicy(minNetRR=DEFAULT_MIN_NET_RR) else RiskPolicy(c.d("notional"),c.d("risk_pct"),c.d("daily_loss"),c.l("max_positions").toInt(),c.l("break_even")!=0L,c.l("leverage").toInt(),db.rawQuery("SELECT count FROM risk_target_count WHERE id=1",null).use{r->if(r.moveToFirst())r.getInt(0)else 0},if(db.rawQuery("SELECT enabled FROM risk_amount_mode WHERE id=1",null).use{r->r.moveToFirst()&&r.getInt(0)==1})PositionSizing.AMOUNT else db.rawQuery("SELECT mode FROM risk_sizing WHERE id=1",null).use{r->if(r.moveToFirst())PositionSizing.valueOf(r.getString(0))else PositionSizing.RISK},0.0,db.rawQuery("SELECT maximum FROM risk_trade_loss WHERE id=1",null).use{r->if(r.moveToFirst())r.getDouble(0)else 0.0}) }
        override fun saveRiskPolicy(value: RiskPolicy) { check(db.insertWithOnConflict("risk_policy",null,ContentValues().apply { put("id",1); put("notional",value.maxNotional); put("risk_pct",value.riskPercent); put("daily_loss",value.dailyLoss); put("max_positions",value.maxPositions); put("break_even",if(value.breakEven)1 else 0); put("leverage",value.leverage) },SQLiteDatabase.CONFLICT_REPLACE)!=-1L);check(db.insertWithOnConflict("risk_target_count",null,ContentValues().apply{put("id",1);put("count",value.targetCount)},SQLiteDatabase.CONFLICT_REPLACE)!=-1L);check(db.insertWithOnConflict("risk_sizing",null,ContentValues().apply{put("id",1);put("mode",if(value.sizing==PositionSizing.AMOUNT)PositionSizing.FIXED_MARGIN.name else value.sizing.name)},SQLiteDatabase.CONFLICT_REPLACE)!=-1L);check(db.insertWithOnConflict("risk_amount_mode",null,ContentValues().apply{put("id",1);put("enabled",if(value.sizing==PositionSizing.AMOUNT)1 else 0)},SQLiteDatabase.CONFLICT_REPLACE)!=-1L);check(db.insertWithOnConflict("risk_trade_loss",null,ContentValues().apply{put("id",1);put("maximum",value.maxTradeLoss)},SQLiteDatabase.CONFLICT_REPLACE)!=-1L) }
        override fun reservedOpenRisk():Double{
            val ids=db.rawQuery("SELECT id FROM paper_position WHERE account_id=? AND status!='CLOSED'",arrayOf(accountId().toString())).use{c->buildList{while(c.moveToNext())add(c.getString(0))}}
            return ids.sumOf{id->
                val p=paperPosition(id)
                val f=forecast(id)
                if(p==null||f==null)Double.POSITIVE_INFINITY else VirtualRiskBudget.initialLoss(p,f.candidate)
            }
        }
        override fun closedNetSince(time: Long): Double = db.rawQuery("SELECT COALESCE(SUM(realized),0) FROM paper_position WHERE account_id=? AND status='CLOSED' AND ended>=?",arrayOf(accountId().toString(),time.toString())).use { it.moveToFirst(); it.getDouble(0) }
        override fun uncertainPositions(asset: String): List<PaperPosition> = db.rawQuery("SELECT * FROM paper_position WHERE account_id=? AND asset=? AND status='UNVERIFIED'",arrayOf(accountId().toString(),asset)).use { c -> buildList { while(c.moveToNext()) add(c.readPaper()) } }
        override fun statistics(): StatisticsSnapshot {
            val id=accountId(); val builder=ClosedStatsBuilder(initial(id))
            db.rawQuery("SELECT f.setup,f.version,p.ended,p.realized,p.fees FROM paper_position p JOIN forecast f ON f.id=p.id WHERE p.account_id=? AND p.status='CLOSED' AND p.ended IS NOT NULL ORDER BY p.ended,p.id",arrayOf(id.toString())).use { c ->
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
            return StatisticsSnapshot(builder.build().copy(deposits=deposits(id)),ForecastMethodStats(working,shadow),capitalCycle())
        }
        override fun closedPaperPage(limit:Int,offset:Int):List<PaperPosition> = db.rawQuery("SELECT * FROM paper_position WHERE account_id=? AND status='CLOSED' ORDER BY ended DESC,id DESC LIMIT ? OFFSET ?",arrayOf(accountId().toString(),limit.toString(),offset.toString())).use { c -> buildList { while(c.moveToNext()) add(c.readPaper()) } }
        private fun count(sql: String): Int = db.rawQuery(sql,null).use { it.moveToFirst(); it.getInt(0) }
        override fun summary() = LedgerSummary(count("SELECT COUNT(*) FROM forecast WHERE route='WORKING'"),count("SELECT COUNT(*) FROM forecast WHERE route='SHADOW'"),count("SELECT COUNT(*) FROM outcome"))
    }
}
