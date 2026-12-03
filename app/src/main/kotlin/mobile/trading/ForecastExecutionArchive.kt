package mobile.trading

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import core.*
import org.json.JSONObject

/** Previous cycles survive subsequent entries. Current intent is still owned by DemoAutoStore. */
internal class DemoExecutionArchive(context:Context):SQLiteOpenHelper(context.applicationContext,"demo_execution_archive.db",null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE cycles (signal TEXT PRIMARY KEY NOT NULL, state TEXT NOT NULL)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported migration")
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
internal data class ForecastExecution(val paper:PaperPosition?,val demo:JSONObject?,val fills:List<DemoFill>)
internal fun loadForecastExecutions(context:Context,ledger:SqlLedger,ids:Set<String>):Map<String,ForecastExecution>{
    if(ids.isEmpty())return emptyMap()
    val paper=ledger.trackingTransaction{val tx=this as PaperTransaction;ids.associateWith{tx.paperPosition(it)}}
    val archived=DemoExecutionArchive(context).use{it.read(ids)}.toMutableMap()
    // Read current after archive. If begin raced, a missing old cycle is recovered on the next UI refresh.
    DemoAutoStore(context).states().forEach{s->val id=s.optString("signal");if(id in ids)archived[id]=s}
    return DemoHistoryDb(context).use{db->ids.associateWith{id->
        val s=archived[id]
        val fills=if(s==null)emptyList()else{
            val orderIds=mutableSetOf<String>()
            for(k in listOf("entryOrderId","exitOrderId","slOrderId","beOrderId"))s.optString(k).takeIf{it.matches(Regex("[0-9]+"))&&it!="0"}?.let{orderIds.add(it)}
            val targets=s.optJSONObject("targetResults")
            targets?.keys()?.forEach{k->targets.optJSONObject(k)?.optString("orderId")?.takeIf{it.matches(Regex("[0-9]+"))&&it!="0"}?.let{orderIds.add(it)}}
            db.fillsForOrders(s.getString("account"),s.getString("symbol"),orderIds)
        }
        ForecastExecution(paper[id],s,fills)
    }}
}
