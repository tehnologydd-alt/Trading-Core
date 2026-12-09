package mobile.trading

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import core.*
import org.json.JSONObject

/** Previous cycles survive subsequent entries. Current intent is still owned by DemoAutoStore. */
internal class DemoExecutionArchive(context:Context):SQLiteOpenHelper(context.applicationContext,"demo_execution_archive.db",null,2){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE cycles (signal TEXT PRIMARY KEY NOT NULL, state TEXT NOT NULL)")
        createSettlements(db)
    }
    private fun createSettlements(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE settlements (account TEXT NOT NULL, signal TEXT NOT NULL, checked INTEGER NOT NULL, result TEXT NOT NULL, PRIMARY KEY(account,signal))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        require(oldVersion==1&&newVersion==2);createSettlements(db)
    }
    fun allCycles():List<JSONObject> = readableDatabase.rawQuery("SELECT state FROM cycles",null).use{c->buildList{
        while(c.moveToNext())add(JSONObject(c.getString(0)))
    }}
    fun settlement(account:String,signal:String):JSONObject?=readableDatabase.rawQuery("SELECT result FROM settlements WHERE account=? AND signal=?",arrayOf(account,signal)).use{c->if(c.moveToFirst())JSONObject(c.getString(0))else null}
    fun settlements(account:String):Map<String,JSONObject> = readableDatabase.rawQuery("SELECT signal,result FROM settlements WHERE account=?",arrayOf(account)).use{c->buildMap{
        while(c.moveToNext())put(c.getString(0),JSONObject(c.getString(1)))
    }}
    fun saveSettlement(account:String,signal:String,result:JSONObject){
        check(writableDatabase.insertWithOnConflict("settlements",null,ContentValues().apply{
            put("account",account);put("signal",signal);put("checked",result.getLong("checked"));put("result",result.toString())
        },SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
    }
    fun save(s:JSONObject){
        check(writableDatabase.insertWithOnConflict("cycles",null,ContentValues().apply{put("signal",s.getString("signal"));put("state",s.toString())},SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
    }
    fun read(ids:Set<String>):Map<String,JSONObject>{
        if(ids.isEmpty())return emptyMap()
        require(ids.size<=501)
        return readableDatabase.rawQuery("SELECT signal,state FROM cycles WHERE signal IN ("+ids.joinToString(","){"?"}+")",ids.toTypedArray()).use{c->buildMap{
            while(c.moveToNext())put(c.getString(0),JSONObject(c.getString(1)))
        }}
    }
}
internal data class CompactQuality(val score:Int?,val preliminary:Boolean)
internal data class ForecastExecution(val paper:PaperPosition?,val demo:JSONObject?,val fills:List<DemoFill>,val settlement:JSONObject?=null,val virtualEntry:VirtualEntryResult?=null,val live:LiveCycleRecord?=null,val liveSettlement:JSONObject?=null,val liveTargets:Map<String,LiveJournalRow> = emptyMap(),val virtualPreview:VirtualChartBudget?=null,val liveTest:LiveOrderPlan?=null,val demoPolicy:RiskPolicy?=null,val livePolicy:RiskPolicy?=null,val qualityDecision:EntryQualityDecision?=null,val qualityControl:PaperPosition?=null,val compactQuality:CompactQuality?=null,val virtualHistory:VirtualExecutionHistory?=null)
internal fun loadForecastExecutions(context:Context,ledger:SqlLedger,ids:Set<String>):Map<String,ForecastExecution>{
    if(ids.isEmpty())return emptyMap()
    val (snapshot,history)=ledger.trackingTransaction{
        val tx=this as RiskTransaction
        val now=System.currentTimeMillis()
        val paper=ids.associateWith{tx.paperPosition(it)}
        val history=ids.filter{paper[it]!=null}.associateWith{(this as StatisticsTransaction).executionHistory(it)}
        Triple(paper,ids.associateWith{virtualEntry(it)},VirtualChartBudget(tx.paperAccount(),tx.riskPolicy(),tx.closedNetSince(now/86_400_000L*86_400_000L),now)) to history
    }
    val (paper,audit,budget)=snapshot
    val quality=ledger.trackingTransaction{val tx=this as VirtualEvidenceTransaction;ids.associateWith{val d=entryQuality(it);d to (if(d?.virtualAllowed==false)tx.shadowPosition(it)else null)}}
    val compact=ledger.compactQualities(ids)
    val demoPolicy=runCatching{DemoRiskStore(context,{budget.policy}).read()}.getOrNull()
    val livePolicy=runCatching{LivePreparationStore(context).risk.read()}.getOrNull()
    val live=runCatching{
        val (api,key)=DemoVault(context,AccountEnvironment.LIVE).read()
        try{val account=demoFingerprint(api);LiveCycleDb(context).use{Triple(it.forSignals(account,ids),it.settlements(account),LiveValidationJournal(context).use{j->j.acceptedPlans(account,ids)})}}finally{key.fill(0)}
    }.getOrNull()
    val archived=DemoExecutionArchive(context).use{it.read(ids)}.toMutableMap()
    // Read current after archive. If begin raced, a missing old cycle is recovered on the next UI refresh.
    DemoAutoStore(context).states().forEach{s->val id=s.optString("signal");if(id in ids)archived[id]=s}
    return DemoExecutionArchive(context).use{settlements->DemoHistoryDb(context).use{db->ids.associateWith{id->
        val stored=archived[id]
        val s=stored?.let{TradingRuntime.get(context).demoObserver.orderCache.overlay(it)}
        val fills=if(s==null)emptyList()else{
            val orderIds=mutableSetOf<String>()
            for(k in listOf("entryOrderId","exitOrderId","slOrderId","beOrderId","trailOrderId","stopOrder_r1","stopOrder_r2","stopOrder_f1","stopOrder_f2"))s.optString(k).takeIf{it.matches(Regex("[0-9]+"))&&it!="0"}?.let{orderIds.add(it)}
            val targets=s.optJSONObject("targetResults")
            targets?.keys()?.forEach{k->targets.optJSONObject(k)?.optString("orderId")?.takeIf{it.matches(Regex("[0-9]+"))&&it!="0"}?.let{orderIds.add(it)}}
            db.fillsForOrders(s.getString("account"),s.getString("symbol"),orderIds)
        }
        val cycle=live?.first?.get(id)
        val targets=cycle?.let{r->runCatching{LiveOrderJournal(context).use{it.cycleTargets(r)}}.getOrDefault(emptyMap())}.orEmpty()
        ForecastExecution(paper[id],s,fills,s?.let{settlements.settlement(it.getString("account"),id)},audit[id],cycle,live?.second?.get(id),targets,budget,live?.third?.get(id),demoPolicy,livePolicy,quality[id]?.first,quality[id]?.second,compact[id],history[id])
    }}}
}
