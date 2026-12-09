package mobile.trading

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Full local snapshot, never a replay of exchange requests. No credential store access. */
internal object FullBackup {
    private const val FORMAT="trading-core-backup-v3"
    private const val LEGACY_FORMAT="trading-core-backup-v2"
    private const val MAX=512L*1024*1024
    private const val META_MAX=4L*1024*1024
    private val dbNames=listOf("trading.db","demo_forecast.db","demo_execution_archive.db","demo_history.db")
    private val liveNames=listOf("live_history.db","live_order_journal.db","live_validation.db","live_entry_queue.db","live_cycles.db")
    private val legacyNames=dbNames+"settings.json"
    private val names=legacyNames+liveNames
    private fun archiveNames(dir:File):List<String>{
        val present=liveNames.filter{File(dir,it).isFile}
        check(present.isEmpty()||present==liveNames){"Неполный комплект LIVE"}
        return if(present.isEmpty())legacyNames else names
    }
    private fun rollback(c:Context)=File(c.filesDir,"full-backup-rollback")
    private fun ready(c:Context)=File(rollback(c),"ready")
    fun blocked(c:Context)=ready(c).exists()
    private fun hash(f:File):String{
        val d=MessageDigest.getInstance("SHA-256")
        f.inputStream().use{input->val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;d.update(b,0,n)}}
        return d.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun assets(j:JSONArray):List<String> = List(j.length()){j.getString(it)}.also{
        require(it.size in 1..3&&it.distinct().size==it.size&&it.all{s->s.matches(Regex("[A-Z0-9]{1,20}USDT"))})
    }
    private fun idle(r:TradingRuntime){
        check(!r.status.value.running&&!r.status.value.busy&&!r.wantsMonitoring()){"Остановите наблюдение после завершения управляемых сделок"}
    }
    private fun safeCycles(c:Context){
        check(!LiveCycleDb(c).use{it.hasActive()}){"Есть незавершённый цикл LIVE; резервирование и восстановление заблокированы"}
        check(!DemoAutoStore(c).active()){"Есть незавершённые циклы DEMO; резервирование и восстановление заблокированы"}
        check(DemoIntentJournal(c).read()?.let{DemoOrderProtocol.terminal(it.status)}!=false){"Есть незавершённый ручной ордер DEMO"}
    }
    private fun policy(j:JSONObject)=RiskPolicy(j.getDouble("margin"),j.getDouble("risk"),j.getDouble("daily"),j.getInt("positions"),true,j.getInt("leverage"),j.optInt("targetCount",0),PositionSizing.valueOf(j.optString("sizing","RISK")),0.0,j.optDouble("maxTradeLoss",0.0)).also{require(it.maxPositions in 1..3)}
    private fun intent(j:JSONObject)=DemoIntent(j.getString("id"),j.getString("symbol"),j.getString("account"),j.getString("status"),j.getString("executed"),j.getString("exchangeId"),j.getString("detail"),j.getString("side"),j.getString("quantity"),j.getString("price"))
    private fun intentJson(i:DemoIntent)=JSONObject().put("id",i.id).put("symbol",i.symbol).put("account",i.account).put("status",i.status).put("executed",i.executed).put("exchangeId",i.exchangeId).put("detail",i.detail).put("side",i.side).put("quantity",i.quantity).put("price",i.price)
    private fun settings(r:TradingRuntime):JSONObject{
        val c=r.context;val store=DemoAutoStore(c)
        val p=DemoRiskStore(c,{PaperManager(r.ledger).risk()}).read()
        return JSONObject().put("liveFavorites",JSONArray(r.portfolio.favorites.value)).put("demoFavorites",JSONArray(r.demoPortfolio.favorites.value))
            .put("risk",JSONObject().put("margin",p.maxNotional).put("risk",p.riskPercent).put("daily",p.dailyLoss).put("positions",p.maxPositions).put("leverage",p.leverage).put("targetCount",p.targetCount).put("sizing",p.sizing.name).put("minNetRR",p.minNetRR).put("maxTradeLoss",p.maxTradeLoss))
            .put("cycles",JSONArray(store.states())).put("attempt",store.lastAttempt())
            .put("liveMode",LivePreparationStore(c).mode()).put("liveRisk",LivePreparationStore(c).risk.read().let{v->JSONObject().put("margin",v.maxNotional).put("risk",v.riskPercent).put("daily",v.dailyLoss).put("positions",v.maxPositions).put("leverage",v.leverage).put("targetCount",v.targetCount).put("sizing",v.sizing.name).put("minNetRR",v.minNetRR).put("maxTradeLoss",v.maxTradeLoss)})
            .put("manual",DemoIntentJournal(c).read()?.let(::intentJson)?:JSONObject.NULL)
            .put("alerts",TradingAlerts.exportSettings(c))
            .put("forecastMarks",ForecastMarks(c).export())
    }
    private fun cycles(j:JSONObject):List<JSONObject>{
        val a=j.getJSONArray("cycles")
        require(a.length()<=3)
        return List(a.length()){a.getJSONObject(it)}.also{rows->
            require(rows.all{it.getString("phase")=="DONE"&&it.getString("signal").isNotBlank()&&it.getString("account").matches(Regex("[a-f0-9]{64}"))&&it.getString("symbol").matches(Regex("[A-Z0-9]{1,20}USDT"))})
            require(rows.map{it.getString("signal")}.distinct().size==rows.size)
        }
    }
    private fun verifySettings(j:JSONObject){
        assets(j.getJSONArray("liveFavorites"));assets(j.getJSONArray("demoFavorites"))
        if(j.has("forecastMarks"))ForecastMarks.decode(j.getJSONArray("forecastMarks"))
        policy(j.getJSONObject("risk"));cycles(j);require(j.getLong("attempt")>=0)
        j.optJSONObject("liveRisk")?.let{policy(it)};require(j.optString("liveMode","MANUAL") in setOf("MANUAL","AUTO"))
        j.optJSONObject("manual")?.let{val i=intent(it);require(DemoOrderProtocol.terminal(i.status)&&i.symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&i.account.matches(Regex("[a-f0-9]{64}")))}
    }
    private fun checkDb(f:File,version:Int,legacyLiveCycle:Boolean=false){
        require(f.length() in 1..MAX)
        SQLiteDatabase.openDatabase(f.absolutePath,null,SQLiteDatabase.OPEN_READONLY).use{db->
            check(db.version==version||(version==27&&db.version in 10..26)||(legacyLiveCycle&&version==3&&db.version==2)){"Версия "+f.name+" несовместима"}
            db.rawQuery("PRAGMA integrity_check",null).use{check(it.moveToFirst()&&it.getString(0)=="ok"&&!it.moveToNext()){"Повреждена "+f.name}}
            db.rawQuery("PRAGMA foreign_key_check",null).use{check(!it.moveToFirst()){"Нарушены связи "+f.name}}
        }
    }
    private fun snapshot(helper:SQLiteOpenHelper,dest:File,version:Int){
        val db=helper.writableDatabase
        if(db.isWriteAheadLoggingEnabled)db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null).use{check(it.moveToFirst()&&it.getInt(0)==0){"SQLite занят"}}
        val source=File(db.path);helper.close()
        check(!File(source.path+"-wal").let{it.exists()&&it.length()>0}){"Есть незаписанный WAL"}
        source.copyTo(dest,true);checkDb(dest,version)
    }
    private fun capture(r:TradingRuntime,dir:File){
        check(dir.isDirectory||dir.mkdirs())
        safeCycles(r.context)
        synchronized(r.tracker){r.ledger.snapshotTo(File(dir,dbNames[0]))}
        synchronized(r.demoTracker){r.demoLedger.snapshotTo(File(dir,dbNames[1]))}
        DemoExecutionArchive(r.context).use{snapshot(it,File(dir,dbNames[2]),2)}
        DemoHistoryDb(r.context).use{snapshot(it,File(dir,dbNames[3]),1)}
        DemoHistoryDb(r.context,AccountEnvironment.LIVE).use{snapshot(it,File(dir,liveNames[0]),1)}
        LiveOrderJournal(r.context).use{snapshot(it,File(dir,liveNames[1]),2)}
        LiveValidationJournal(r.context).use{snapshot(it,File(dir,liveNames[2]),1)}
        LiveEntryQueueDb(r.context).use{snapshot(it,File(dir,liveNames[3]),1)}
        LiveCycleDb(r.context).use{snapshot(it,File(dir,liveNames[4]),3)}
        val j=settings(r);verifySettings(j);File(dir,"settings.json").writeText(j.toString())
        names.forEach{f->java.io.RandomAccessFile(File(dir,f),"rw").use{it.fd.sync()}}
    }
    private fun validate(dir:File):JSONObject{
        dbNames.zip(listOf(27,27,2,1)).forEach{(n,v)->checkDb(File(dir,n),v)}
        if(archiveNames(dir)==names){
            liveNames.zip(listOf(1,2,1,1,3)).forEach{(n,v)->checkDb(File(dir,n),v,n==liveNames[4])}
            SQLiteDatabase.openDatabase(File(dir,liveNames[4]).absolutePath,null,SQLiteDatabase.OPEN_READONLY).use{db->
                db.rawQuery("SELECT account,signal,mode,revision,state,phase FROM cycles",null).use{c->while(c.moveToNext()){
                    val state=LiveCycleCodec.decode(c.getString(4))
                    LiveCycleRecord(c.getString(0),c.getString(2),c.getLong(3),state)
                    check(state.plan.signal==c.getString(1)&&state.phase.name==c.getString(5)&&state.phase in setOf(LiveCyclePhase.READY,LiveCyclePhase.DONE)){"Архив содержит активный цикл LIVE"}
                }}
            }
        }
        val j=JSONObject(File(dir,"settings.json").readText());verifySettings(j)
        return j
    }
    private fun replaceRows(helper:SQLiteOpenHelper,file:File,tables:List<String>,legacyLiveCycle:Boolean=false){
        val db=helper.writableDatabase
        db.execSQL("ATTACH DATABASE ? AS restored",arrayOf(file.absolutePath))
        try{
            db.beginTransaction()
            try{
                fun schema(prefix:String)=db.rawQuery("SELECT type,name,sql FROM "+prefix+".sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY type,name",null).use{c->buildList{while(c.moveToNext())add(Triple(c.getString(0),c.getString(1),c.getString(2).trim()))}}
                val mainSchema=schema("main");val sourceSchema=schema("restored")
                val legacy=legacyLiveCycle&&sourceSchema.none{it.second=="cycle_revisions"}
                check(if(legacy)mainSchema.filter{it.second!="cycle_revisions"}==sourceSchema else mainSchema==sourceSchema){"Схема "+file.name+" не совпадает"}
                tables.asReversed().forEach{db.execSQL("DELETE FROM main."+it)}
                tables.filterNot{legacy&&it=="cycle_revisions"}.forEach{db.execSQL("INSERT INTO main."+it+" SELECT * FROM restored."+it)}
                if(legacy)db.execSQL("INSERT INTO main.cycle_revisions(account,signal,revision,recorded,state) SELECT account,signal,revision,updated,state FROM main.cycles")
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }finally{db.execSQL("DETACH DATABASE restored")}
    }
    private fun apply(r:TradingRuntime,dir:File){
        val j=validate(dir);val c=r.context
        safeCycles(c)
        val live=assets(j.getJSONArray("liveFavorites"));val demo=assets(j.getJSONArray("demoFavorites"))
        synchronized(r.tracker){r.ledger.restoreSnapshot(File(dir,dbNames[0]),live.toSet()){r.portfolio.restoreSelection(live)}}
        synchronized(r.demoTracker){r.demoLedger.restoreSnapshot(File(dir,dbNames[1]),demo.toSet()){r.demoPortfolio.restoreSelection(demo)}}
        DemoExecutionArchive(c).use{replaceRows(it,File(dir,dbNames[2]),listOf("cycles","settlements"))}
        DemoHistoryDb(c).use{replaceRows(it,File(dir,dbNames[3]),listOf("fills","funding"))}
        if(archiveNames(dir)==names){
            DemoHistoryDb(c,AccountEnvironment.LIVE).use{replaceRows(it,File(dir,liveNames[0]),listOf("fills","funding"))}
            LiveOrderJournal(c).use{replaceRows(it,File(dir,liveNames[1]),listOf("orders","algo_orders"))}
            LiveValidationJournal(c).use{replaceRows(it,File(dir,liveNames[2]),listOf("validation"))}
            LiveEntryQueueDb(c).use{replaceRows(it,File(dir,liveNames[3]),listOf("queue"))}
            LiveCycleDb(c).use{replaceRows(it,File(dir,liveNames[4]),listOf("cycles","settlements","cycle_revisions"),true)}
        }
        DemoRiskStore(c,{PaperManager(r.ledger).risk()}).save(policy(j.getJSONObject("risk")))
        j.optJSONObject("liveRisk")?.let{LivePreparationStore(c).risk.save(policy(it))}
        j.optJSONObject("alerts")?.let{TradingAlerts.restoreSettings(c,it)}
        j.optJSONArray("forecastMarks")?.let{ForecastMarks(c).restore(it)}
        LivePreparationStore(c).saveMode("MANUAL")
        DemoAutoStore(c).restoreCompleted(cycles(j),j.getLong("attempt"))
        DemoIntentJournal(c).restoreTerminal(j.optJSONObject("manual")?.let(::intent))
        r.setWanted(false)
    }
    private fun temp(c:Context)=File.createTempFile("full-backup-","",c.cacheDir).let{check(it.delete()&&it.mkdir());it}
    internal fun isFull(input:InputStream):Boolean=ZipInputStream(input.buffered()).use{z->
        if(z.nextEntry?.name!="manifest.json")false else {
            val out=java.io.ByteArrayOutputStream();val b=ByteArray(4096)
            while(true){val n=z.read(b);if(n<0)break;check(out.size()+n<=65536);out.write(b,0,n)}
            JSONObject(out.toString("UTF-8")).optString("format") in setOf(FORMAT,LEGACY_FORMAT)
        }
    }
    private fun writeZip(dir:File,out:java.io.OutputStream):Long{
        val entries=JSONObject()
        names.forEach{n->val f=File(dir,n);check(f.length() in 1..(if(n=="settings.json")META_MAX else MAX));entries.put(n,JSONObject().put("bytes",f.length()).put("sha256",hash(f)))}
        val manifest=JSONObject().put("format",FORMAT).put("created",System.currentTimeMillis()).put("files",entries)
        ZipOutputStream(out.buffered()).use{z->
            z.putNextEntry(ZipEntry("manifest.json"));z.write(manifest.toString().toByteArray(Charsets.UTF_8));z.closeEntry()
            names.forEach{n->z.putNextEntry(ZipEntry(n));File(dir,n).inputStream().use{it.copyTo(z)};z.closeEntry()}
        }
        return names.sumOf{File(dir,it).length()}
    }
    internal fun unpack(input:InputStream,dir:File){
        val seen=mutableSetOf<String>();var manifest:JSONObject?=null
        ZipInputStream(input.buffered()).use{z->
            while(true){
                val e=z.nextEntry?:break
                check(!e.isDirectory&&seen.add(e.name)&&e.name in names+"manifest.json"){"Недопустимая запись архива"}
                val f=File(dir,e.name);val limit=when(e.name){"manifest.json"->65536L;"settings.json"->META_MAX;else->MAX}
                f.outputStream().use{out->val b=ByteArray(65536);var size=0L;while(true){val n=z.read(b);if(n<0)break;size+=n;check(size<=limit){"Архив превышает предел"};out.write(b,0,n)}}
                if(e.name=="manifest.json")manifest=JSONObject(f.readText())
                z.closeEntry()
            }
        }
        val m=checkNotNull(manifest)
        val expected=when(m.getString("format")){FORMAT->names;LEGACY_FORMAT->legacyNames;else->error("Несовместимый архив")}
        check(seen==(expected+"manifest.json").toSet())
        val entries=m.getJSONObject("files");check(entries.keys().asSequence().toSet()==expected.toSet())
        expected.forEach{n->val f=File(dir,n);val x=entries.getJSONObject(n);check(f.length()==x.getLong("bytes")&&hash(f)==x.getString("sha256")){"Контрольная сумма "+n+" не совпадает"}}
        validate(dir)
    }
    suspend fun export(r:TradingRuntime,destination:Uri):Long=withContext(Dispatchers.IO){
        idle(r);check(!blocked(r.context)){"Сначала завершите откат"}
        r.monitorLock.withLock{
            idle(r)
            r.setStatus(MonitorStatus(busy=true,detail="Создание полной копии"))
            val dir=temp(r.context)
            try{
                synchronized(DemoExecutionLock){capture(r,dir)}
                checkNotNull(r.context.contentResolver.openOutputStream(destination,"w")).use{writeZip(dir,it)}
            }finally{dir.deleteRecursively();r.setStatus(MonitorStatus(detail="Наблюдение остановлено"))}
        }
    }
    suspend fun restore(r:TradingRuntime,source:Uri)=withContext(Dispatchers.IO+NonCancellable){
        idle(r);check(!blocked(r.context)){"Сначала восстановите данные до прерванного импорта"}
        r.monitorLock.withLock{
            idle(r);val dir=temp(r.context);val old=rollback(r.context)
            r.setStatus(MonitorStatus(busy=true,detail="Восстановление полной копии"))
            try{
                checkNotNull(r.context.contentResolver.openInputStream(source)).use{unpack(it,dir)}
                synchronized(DemoExecutionLock){
                    safeCycles(r.context)
                    check(!blocked(r.context));old.deleteRecursively();capture(r,old)
                    java.io.FileOutputStream(ready(r.context)).use{it.write(1);it.fd.sync()}
                    try{apply(r,dir)}
                    catch(e:Exception){
                        try{apply(r,old);check(ready(r.context).delete());old.deleteRecursively()}
                        catch(rollbackError:Exception){throw IllegalStateException("Восстановление прервано; требуется откат в настройках",rollbackError)}
                        throw e
                    }
                    check(ready(r.context).delete());old.deleteRecursively()
                }
            }finally{dir.deleteRecursively();r.setStatus(MonitorStatus(detail=if(blocked(r.context))"Требуется откат резервной копии" else "Наблюдение остановлено; автовход после восстановления выключен"))}
        }
    }
    suspend fun recover(r:TradingRuntime)=withContext(Dispatchers.IO+NonCancellable){
        idle(r);check(blocked(r.context))
        r.monitorLock.withLock{
            idle(r);r.setStatus(MonitorStatus(busy=true,detail="Откат восстановления"))
            try{synchronized(DemoExecutionLock){apply(r,rollback(r.context));check(ready(r.context).delete());rollback(r.context).deleteRecursively()}}
            finally{r.setStatus(MonitorStatus(detail=if(blocked(r.context))"Откат не завершён" else "Данные до импорта восстановлены; автовход выключен"))}
        }
    }
}
