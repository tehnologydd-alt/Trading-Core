package mobile.trading

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray
import java.math.BigDecimal

/** Exact decimal serialization: no conversion through Double for trading quantities. */
internal object LiveCycleCodec{
    private fun JSONObject.d(k:String)=getString(k).toBigDecimal()
    private fun JSONObject.od(k:String)=if(isNull(k))null else d(k)
    private fun JSONObject.os(k:String)=if(isNull(k))null else getString(k)
    private fun JSONObject.ol(k:String)=if(isNull(k))null else getLong(k)
    private fun JSONObject.dec(k:String,v:BigDecimal?)=put(k,v?.toPlainString()?:JSONObject.NULL)
    private fun decimals(values:List<BigDecimal>)=JSONArray(values.map{it.toPlainString()})
    private fun list(a:JSONArray)=List(a.length()){a.getString(it).toBigDecimal()}
    fun encode(s:LiveCycleState):String{
        val p=s.plan;val r=s.rules
        val plan=JSONObject().put("signal",p.signal).put("symbol",p.symbol).put("side",p.side)
            .dec("entry",p.entry).dec("stop",p.stop).put("quantities",decimals(p.quantities)).put("targets",decimals(p.targets)).put("leverage",p.leverage).dec("fee",p.fee).put("priorityTargets",p.priorityTargets).put("minNetRR",p.minNetRR).put("coverInitialRisk",p.coverInitialRisk)
        val rules=JSONObject().dec("tick",r.tick).dec("minPrice",r.minPrice).dec("maxPrice",r.maxPrice)
            .dec("lotStep",r.lotStep).dec("minQty",r.minQty).dec("maxQty",r.maxQty)
            .dec("marketStep",r.marketStep).dec("marketMin",r.marketMin).dec("marketMax",r.marketMax).dec("minNotional",r.minNotional)
        return JSONObject().put("v",1).put("plan",plan).put("rules",rules).put("identity",s.identity).put("phase",s.phase.name)
            .dec("filled",s.filled).dec("average",s.average).put("allocation",JSONArray(s.allocation.map{JSONObject().dec("price",it.price).dec("qty",it.qty)}))
            .put("targetIndex",s.targetIndex).put("activeStop",s.activeStop?:JSONObject.NULL).dec("activePrice",s.activePrice)
            .put("pendingStop",s.pendingStop?:JSONObject.NULL).dec("pendingPrice",s.pendingPrice).put("pendingStage",s.pendingStage)
            .put("stage",s.stage).put("flatSince",s.flatSince?:JSONObject.NULL).put("message",s.message).apply{if(s.retryCount!=0)put("retryCount",s.retryCount);if(s.retryAfter!=0L)put("retryAfter",s.retryAfter)}.toString()
    }
    fun decode(raw:String):LiveCycleState{
        val j=JSONObject(raw);require(j.getInt("v")==1)
        val p=j.getJSONObject("plan");val r=j.getJSONObject("rules")
        val plan=LiveOrderPlan(p.getString("signal"),p.getString("symbol"),p.getString("side"),p.d("entry"),p.d("stop"),list(p.getJSONArray("quantities")),list(p.getJSONArray("targets")),p.getInt("leverage"),p.d("fee"),p.optBoolean("priorityTargets",false),p.optDouble("minNetRR",0.0),p.optBoolean("coverInitialRisk",false))
        val rules=VirtualSymbolRules(r.d("tick"),r.d("minPrice"),r.d("maxPrice"),r.d("lotStep"),r.d("minQty"),r.d("maxQty"),r.d("marketStep"),r.d("marketMin"),r.d("marketMax"),r.d("minNotional"))
        val a=j.getJSONArray("allocation")
        return LiveCycleState(plan,j.getString("identity"),rules,LiveCyclePhase.valueOf(j.getString("phase")),j.d("filled"),j.od("average"),List(a.length()){val t=a.getJSONObject(it);DemoTarget(t.d("price"),t.d("qty"))},
            j.getInt("targetIndex"),j.os("activeStop"),j.od("activePrice"),j.os("pendingStop"),j.od("pendingPrice"),j.getInt("pendingStage"),j.getInt("stage"),j.ol("flatSince"),j.getString("message"),j.optInt("retryCount",0),j.optLong("retryAfter",0L))
    }
}
internal data class LiveRevision(val revision:Long,val time:Long,val state:LiveCycleState)
internal class LiveCycleDb(context:Context,databaseName:String="live_cycles.db"):SQLiteOpenHelper(context.applicationContext,databaseName,null,3),LiveCyclePersistence{
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE cycles (account TEXT NOT NULL,signal TEXT NOT NULL,mode TEXT NOT NULL,revision INTEGER NOT NULL,state TEXT NOT NULL,phase TEXT NOT NULL,updated INTEGER NOT NULL,PRIMARY KEY(account,signal))")
        createSettlements(db)
        createRevisions(db)
    }
    private fun createSettlements(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE settlements (account TEXT NOT NULL,signal TEXT NOT NULL,checked INTEGER NOT NULL,status TEXT NOT NULL,result TEXT NOT NULL,PRIMARY KEY(account,signal))")
    }
    private fun createRevisions(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE cycle_revisions (account TEXT NOT NULL,signal TEXT NOT NULL,revision INTEGER NOT NULL,recorded INTEGER NOT NULL,state TEXT NOT NULL,PRIMARY KEY(account,signal,revision))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        require(oldVersion in 1..2&&newVersion==3)
        if(oldVersion==1)createSettlements(db)
        createRevisions(db)
        // Only the last known state is recoverable from the legacy schema.
        db.execSQL("INSERT INTO cycle_revisions(account,signal,revision,recorded,state) SELECT account,signal,revision,updated,state FROM cycles")
    }
    private fun appendRevision(db:SQLiteDatabase,account:String,signal:String,revision:Long,now:Long,state:LiveCycleState){
        db.insertOrThrow("cycle_revisions",null,ContentValues().apply{
            put("account",account);put("signal",signal);put("revision",revision);put("recorded",now);put("state",LiveCycleCodec.encode(state))
        })
    }
    fun revisions(account:String,signal:String,limit:Int=100):List<LiveRevision>{
        return readableDatabase.rawQuery("SELECT revision,recorded,state FROM cycle_revisions WHERE account=? AND signal=? ORDER BY revision DESC LIMIT ?",arrayOf(account,signal,limit.coerceIn(1,500).toString())).use{c->
            buildList{while(c.moveToNext())add(LiveRevision(c.getLong(0),c.getLong(1),LiveCycleCodec.decode(c.getString(2))))}
        }.asReversed()
    }
    fun settlements(account:String):Map<String,JSONObject> = readableDatabase.rawQuery("SELECT signal,result FROM settlements WHERE account=?",arrayOf(account)).use{c->buildMap{
        while(c.moveToNext())put(c.getString(0),JSONObject(c.getString(1)))
    }}
    fun autoSettlements(account:String):Map<String,JSONObject> = readableDatabase.rawQuery("SELECT s.signal,s.result FROM settlements s JOIN cycles c ON c.account=s.account AND c.signal=s.signal WHERE s.account=? AND c.mode='AUTO' AND s.status='VERIFIED'",arrayOf(account)).use{c->buildMap{
        while(c.moveToNext())put(c.getString(0),JSONObject(c.getString(1)))
    }}
    fun nextSettlement(account:String):LiveCycleRecord?=rows("account=? AND phase='DONE' AND NOT EXISTS (SELECT 1 FROM settlements a WHERE a.account=cycles.account AND a.signal=cycles.signal AND a.status='VERIFIED')",arrayOf(account)," ORDER BY COALESCE((SELECT checked FROM settlements a WHERE a.account=cycles.account AND a.signal=cycles.signal),0) ASC").firstOrNull{it.state.filled.signum()>0}
    fun saveSettlement(record:LiveCycleRecord,result:JSONObject){
        val status=result.getString("status")
        require(record.state.phase==LiveCyclePhase.DONE&&record.state.filled.signum()>0&&status in setOf("PENDING","VERIFIED"))
        val db=writableDatabase;db.beginTransaction()
        try{
            check(get(record.account,record.state.plan.signal)==record){"Цикл изменён"}
            val existing=db.rawQuery("SELECT status FROM settlements WHERE account=? AND signal=?",arrayOf(record.account,record.state.plan.signal)).use{if(it.moveToFirst())it.getString(0)else null}
            if(existing!="VERIFIED")check(db.insertWithOnConflict("settlements",null,ContentValues().apply{
                put("account",record.account);put("signal",record.state.plan.signal);put("checked",result.getLong("checked"));put("status",status);put("result",result.toString())
            },SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun prepare(record:LiveCycleRecord,now:Long):Boolean{
        require(record.revision==0L&&record.state.phase==LiveCyclePhase.READY&&now>0)
        val db=writableDatabase;db.beginTransaction()
        try{
            val ok=db.insertWithOnConflict("cycles",null,ContentValues().apply{
                put("account",record.account);put("signal",record.state.plan.signal);put("mode",record.mode);put("revision",record.revision)
                put("state",LiveCycleCodec.encode(record.state));put("phase",record.state.phase.name);put("updated",now)
            },SQLiteDatabase.CONFLICT_IGNORE)!=-1L
            if(ok){appendRevision(db,record.account,record.state.plan.signal,0,now,record.state);db.setTransactionSuccessful()}
            return ok
        }finally{db.endTransaction()}
    }
    private fun rows(where:String,args:Array<String>,suffix:String=""):List<LiveCycleRecord> =
        readableDatabase.rawQuery("SELECT account,mode,revision,state,signal,phase FROM cycles WHERE "+where+suffix,args).use{c->buildList{
            while(c.moveToNext()){
                val state=LiveCycleCodec.decode(c.getString(3))
                check(state.plan.signal==c.getString(4)&&state.phase.name==c.getString(5))
                add(LiveCycleRecord(c.getString(0),c.getString(1),c.getLong(2),state))
            }
        }}
    override fun get(account:String,signal:String)=rows("account=? AND signal=?",arrayOf(account,signal)).singleOrNull()
    fun latest(account:String)=rows("account=?",arrayOf(account)," ORDER BY updated DESC LIMIT 10")
    fun updatedAt(record:LiveCycleRecord):Long=readableDatabase.rawQuery("SELECT updated FROM cycles WHERE account=? AND signal=?",arrayOf(record.account,record.state.plan.signal)).use{c->if(c.moveToFirst())c.getLong(0)else Long.MAX_VALUE}
    fun forSignals(account:String,ids:Set<String>):Map<String,LiveCycleRecord>{
        if(ids.isEmpty())return emptyMap()
        require(ids.size<=501)
        return rows("account=? AND signal IN ("+ids.joinToString(","){"?"}+")",(listOf(account)+ids).toTypedArray()).associateBy{it.state.plan.signal}
    }
    fun active()=rows("phase NOT IN ('READY','DONE')",emptyArray())
    fun hasActive()=readableDatabase.rawQuery("SELECT 1 FROM cycles WHERE phase NOT IN ('READY','DONE') LIMIT 1",null).use{it.moveToFirst()}
    override fun commit(previous:LiveCycleRecord,next:LiveCycleState):Boolean{
        require(previous.state.plan==next.plan&&previous.state.rules==next.rules&&previous.state.identity==next.identity&&previous.revision<Long.MAX_VALUE)
        val db=writableDatabase
        db.beginTransaction()
        try{
            if(previous.state.phase==LiveCyclePhase.READY&&next.phase==LiveCyclePhase.ENTRY_PENDING&&hasActive())return false
            val now=System.currentTimeMillis()
            val ok=db.update("cycles",ContentValues().apply{
                put("revision",previous.revision+1);put("state",LiveCycleCodec.encode(next));put("phase",next.phase.name);put("updated",now)
            },"account=? AND signal=? AND mode=? AND revision=? AND state=?",arrayOf(previous.account,previous.state.plan.signal,previous.mode,previous.revision.toString(),LiveCycleCodec.encode(previous.state)))==1
            if(ok){appendRevision(db,previous.account,previous.state.plan.signal,previous.revision+1,now,next);db.setTransactionSuccessful()}
            return ok
        }finally{db.endTransaction()}
    }
}
@Composable internal fun LiveCycleStatusPanel(context:Context){
    var expanded by remember{mutableStateOf(false)}
    var rows by remember{mutableStateOf<List<LiveCycleRecord>>(emptyList())}
    var error by remember{mutableStateOf(false)}
    var audit by remember{mutableStateOf<Map<String,List<LiveRevision>>>(emptyMap())}
    var selected by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(expanded,selected){
        if(!expanded)return@LaunchedEffect
        while(true){
            try{
                val result=withContext(Dispatchers.IO){
                    val (api,key)=DemoVault(context,AccountEnvironment.LIVE).read()
                    try{LiveCycleDb(context).use{db->
                        val account=demoFingerprint(api)
                        db.latest(account) to (selected?.let{mapOf(it to db.revisions(account,it))}?:emptyMap())
                    }}finally{key.fill(0)}
                };rows=result.first;audit=result.second;error=false
            }catch(e:CancellationException){throw e}catch(_:Exception){rows=emptyList();audit=emptyMap();error=true}
            delay(3000)
        }
    }
    OutlinedButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть циклы" else "Торговые циклы LIVE")}
    if(expanded){
        Text("READY — проверен план, реальный вход не отправлен.",style=MaterialTheme.typography.labelSmall)
        if(error)Text("Нет доступа к циклам текущего аккаунта",color=Amber)
        else if(rows.isEmpty())Text("Нет подготовленных циклов")
        rows.forEach{r->
            val p=r.state.plan
            HorizontalDivider()
            Text(p.symbol+" · "+r.mode+" · "+r.state.phase.name,style=MaterialTheme.typography.titleSmall)
            Text("Вход "+p.entry.toPlainString()+" · SL "+p.stop.toPlainString()+" · объём "+p.quantity.toPlainString(),style=MaterialTheme.typography.bodySmall)
            Text("Исполнено "+r.state.filled.toPlainString()+" · ступень SL "+r.state.stage,style=MaterialTheme.typography.bodySmall)
            Text(r.state.message,style=MaterialTheme.typography.bodySmall)
            Text("Client ID "+r.state.identity+" · revision "+r.revision,style=MaterialTheme.typography.labelSmall)
            OutlinedButton(onClick={selected=if(selected==p.signal)null else p.signal}){Text(if(selected==p.signal)"Скрыть журнал" else "Журнал состояния и SL")}
            if(selected==p.signal){
                val history=audit[p.signal].orEmpty()
                if(history.firstOrNull()?.revision?.let{it>0}==true)Text("Ранние ревизии не сохранены или вне последних 100 записей.",color=Amber,style=MaterialTheme.typography.labelSmall)
                history.forEach{h->
                    val x=h.state
                    Text("#"+h.revision+" · "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(h.time))+" · "+x.phase.name,style=MaterialTheme.typography.labelSmall)
                    Text("SL: "+(x.activePrice?.toPlainString()?:"—")+" · ступень "+x.stage+" · ожидается "+(x.pendingPrice?.toPlainString()?:"—"),style=MaterialTheme.typography.bodySmall)
                    Text(x.message,style=MaterialTheme.typography.labelSmall)
                }
                Text("Сохранённые состояния цикла, не отдельные подтверждения биржи. Последние 100 ревизий.",style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
