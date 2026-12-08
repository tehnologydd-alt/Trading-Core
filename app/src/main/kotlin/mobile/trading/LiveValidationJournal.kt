package mobile.trading

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal data class LiveValidationRow(val id:String,val symbol:String,val mode:String,val status:LiveValidationStatus,val at:Long,val detail:String)
internal class LiveValidationJournal(context:Context):SQLiteOpenHelper(context.applicationContext,"live_validation.db",null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE validation (seq INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,client_id TEXT NOT NULL,signal TEXT NOT NULL,symbol TEXT NOT NULL,mode TEXT NOT NULL,plan TEXT NOT NULL,started INTEGER NOT NULL,checked INTEGER NOT NULL,status TEXT NOT NULL,detail TEXT NOT NULL)")
        db.execSQL("CREATE INDEX validation_account ON validation(account,seq)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported migration")
    fun begin(account:String,id:String,p:LiveOrderPlan,mode:String,now:Long):Long{
        require(id==LiveIntentIdentity.forSignal(account,p.signal)&&mode in setOf("MANUAL","AUTO")&&now>0)
        val plan=JSONObject().put("side",p.side).put("entry",p.entry.toPlainString()).put("stop",p.stop.toPlainString())
            .put("quantity",p.quantity.toPlainString()).put("targets",JSONArray(p.targets.map{it.toPlainString()}))
            .put("quantities",JSONArray(p.quantities.map{it.toPlainString()})).put("leverage",p.leverage).put("fee",p.fee.toPlainString()).put("priorityTargets",p.priorityTargets).put("minNetRR",p.minNetRR).put("coverInitialRisk",p.coverInitialRisk)
        return writableDatabase.insertOrThrow("validation",null,ContentValues().apply{
            put("account",account);put("client_id",id);put("signal",p.signal);put("symbol",p.symbol);put("mode",mode);put("plan",plan.toString())
            put("started",now);put("checked",now);put("status",LiveValidationStatus.TEST_PENDING.name);put("detail","Записано до тестового запроса")
        })
    }
    fun finish(seq:Long,status:LiveValidationStatus,now:Long,detail:String){
        require(LiveValidationLifecycle.transition(LiveValidationStatus.TEST_PENDING,status)&&now>0)
        check(writableDatabase.update("validation",ContentValues().apply{put("status",status.name);put("checked",now);put("detail",detail)},"seq=? AND status=?",arrayOf(seq.toString(),LiveValidationStatus.TEST_PENDING.name))==1)
    }
    fun latestAcceptedPlan(account:String):Pair<LiveOrderPlan,Long>?{
        require(account.matches(Regex("[a-f0-9]{64}")))
        return readableDatabase.rawQuery("SELECT signal,symbol,plan,checked FROM validation WHERE account=? AND status='TEST_ACCEPTED' ORDER BY seq DESC LIMIT 1",arrayOf(account)).use{c->
            if(!c.moveToFirst())null else {
                val j=JSONObject(c.getString(2))
                fun decimals(key:String)=j.getJSONArray(key).let{a->List(a.length()){a.getString(it).toBigDecimal()}}
                LiveOrderPlan(c.getString(0),c.getString(1),j.getString("side"),j.getString("entry").toBigDecimal(),j.getString("stop").toBigDecimal(),decimals("quantities"),decimals("targets"),j.getInt("leverage"),j.getString("fee").toBigDecimal(),j.optBoolean("priorityTargets",false),j.optDouble("minNetRR",0.0),j.optBoolean("coverInitialRisk",false)) to c.getLong(3)
            }
        }
    }
    fun acceptedPlans(account:String,ids:Set<String>):Map<String,LiveOrderPlan>{
        require(account.matches(Regex("[a-f0-9]{64}"))&&ids.size<=501)
        if(ids.isEmpty())return emptyMap()
        return readableDatabase.rawQuery("SELECT signal,symbol,plan FROM validation WHERE account=? AND status='TEST_ACCEPTED' AND signal IN ("+ids.joinToString(","){"?"}+") ORDER BY seq DESC",arrayOf(account,*ids.toTypedArray())).use{c->buildMap{
            while(c.moveToNext()){
                val signal=c.getString(0)
                if(!containsKey(signal))runCatching{
                    val j=JSONObject(c.getString(2))
                    fun decimals(key:String)=j.getJSONArray(key).let{a->List(a.length()){a.getString(it).toBigDecimal()}}
                    put(signal,LiveOrderPlan(signal,c.getString(1),j.getString("side"),j.getString("entry").toBigDecimal(),j.getString("stop").toBigDecimal(),decimals("quantities"),decimals("targets"),j.getInt("leverage"),j.getString("fee").toBigDecimal(),j.optBoolean("priorityTargets",false),j.optDouble("minNetRR",0.0),j.optBoolean("coverInitialRisk",false)))
                }
            }
        }}
    }
    fun latest(account:String):List<LiveValidationRow>{
        require(account.matches(Regex("[a-f0-9]{64}")))
        return readableDatabase.rawQuery("SELECT client_id,symbol,mode,status,checked,detail FROM validation WHERE account=? ORDER BY seq DESC LIMIT 30",arrayOf(account)).use{c->buildList{
            while(c.moveToNext())add(LiveValidationRow(c.getString(0),c.getString(1),c.getString(2),LiveValidationStatus.valueOf(c.getString(3)),c.getLong(4),c.getString(5)))
        }}
    }
}
@Composable internal fun LiveValidationJournalPanel(context:Context){
    var expanded by remember{mutableStateOf(false)}
    var rows by remember{mutableStateOf<List<LiveValidationRow>>(emptyList())}
    var error by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(expanded){
        if(!expanded)return@LaunchedEffect
        while(true){
            try{
                rows=withContext(Dispatchers.IO){
                    val vault=DemoVault(context,AccountEnvironment.LIVE)
                    val (api,key)=vault.read()
                    try{LiveValidationJournal(context).use{it.latest(demoFingerprint(api))}}finally{key.fill(0)}
                };error=null
            }catch(e:CancellationException){throw e}catch(e:Exception){rows=emptyList();error="Журнал недоступен: подключите LIVE"}
            delay(3000)
        }
    }
    OutlinedButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть журнал проверок" else "Журнал проверок LIVE")}
    if(expanded){
        Text("Только тестовые заявки. Не являются сделками и не входят в финансовую статистику.",style=MaterialTheme.typography.labelSmall)
        error?.let{Text(it,color=Amber)}
        if(rows.isEmpty()&&error==null)CoreListSection("Проверки LIVE","Тестовые заявки",0,"timeline","Проверок ещё нет.")
        rows.forEach{r->
            HorizontalDivider()
            val label=when(r.status){LiveValidationStatus.TEST_PENDING->"Тест не завершён";LiveValidationStatus.TEST_ACCEPTED->"Тест принят";LiveValidationStatus.TEST_UNCONFIRMED->"Тест не подтверждён"}
            Text(r.symbol+" · "+label,color=if(r.status==LiveValidationStatus.TEST_ACCEPTED)Positive else Amber,style=MaterialTheme.typography.titleSmall)
            Text("Client ID: "+r.id+" · "+r.mode,style=MaterialTheme.typography.labelSmall)
            Text(r.detail+" · "+java.util.Date(r.at),style=MaterialTheme.typography.labelSmall)
        }
    }
}
