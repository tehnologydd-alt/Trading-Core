package mobile.trading

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class LiveJournalRow(val value:LiveOrderObservation,val checked:Long)
internal data class LiveAlgoRow(val value:LiveAlgoObservation,val checked:Long,val child:LiveOrderObservation?=null)
internal class LiveOrderJournal(context:Context):SQLiteOpenHelper(context.applicationContext,"live_order_journal.db",null,2){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE orders (account TEXT NOT NULL,symbol TEXT NOT NULL,id TEXT NOT NULL,client TEXT NOT NULL,side TEXT NOT NULL,position_side TEXT NOT NULL,type TEXT NOT NULL,reduce_only INTEGER NOT NULL,qty TEXT NOT NULL,executed TEXT NOT NULL,status TEXT NOT NULL,updated INTEGER NOT NULL,checked INTEGER NOT NULL,PRIMARY KEY(account,symbol,id))")
        createAlgo(db)
    }
    private fun createAlgo(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE algo_orders (account TEXT NOT NULL,symbol TEXT NOT NULL,id TEXT NOT NULL,client TEXT NOT NULL,side TEXT NOT NULL,position_side TEXT NOT NULL,type TEXT NOT NULL,close_position INTEGER NOT NULL,reduce_only INTEGER NOT NULL,trigger_price TEXT NOT NULL,status TEXT NOT NULL,actual_id TEXT,updated INTEGER NOT NULL,checked INTEGER NOT NULL,PRIMARY KEY(account,symbol,id))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        check(oldVersion==1&&newVersion==2)
        createAlgo(db)
    }
    private fun read(db:SQLiteDatabase,where:String,args:Array<String>,order:String):List<LiveJournalRow>{
        return db.rawQuery("SELECT symbol,id,client,side,position_side,type,reduce_only,qty,executed,status,updated,checked FROM orders WHERE "+where+" ORDER BY "+order,args).use{c->buildList{
            while(c.moveToNext())add(LiveJournalRow(LiveOrderObservation(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getInt(6)!=0,c.getString(7).toBigDecimal(),c.getString(8).toBigDecimal(),c.getString(9),c.getLong(10)),c.getLong(11)))
        }}
    }
    private fun algoRows(db:SQLiteDatabase,where:String,args:Array<String>,order:String):List<LiveAlgoRow>{
        val rows=db.rawQuery("SELECT symbol,id,client,side,position_side,type,close_position,reduce_only,trigger_price,status,actual_id,updated,checked FROM algo_orders WHERE "+where+" ORDER BY "+order,args).use{c->buildList{
            while(c.moveToNext())add(LiveAlgoRow(LiveAlgoObservation(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getInt(6)!=0,c.getInt(7)!=0,c.getString(8).toBigDecimal(),c.getString(9),c.getString(10),c.getLong(11)),c.getLong(12)))
        }}
        return rows
    }
    fun pendingAlgo(account:String)=algoRows(readableDatabase,"account=? AND (status NOT IN ('FINISHED','CANCELED','EXPIRED','REJECTED') OR (actual_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.account=algo_orders.account AND o.symbol=algo_orders.symbol AND o.id=algo_orders.actual_id)))",arrayOf(account),"checked ASC LIMIT 20")
    fun latestAlgo(account:String):List<LiveAlgoRow>{
        val db=readableDatabase
        return algoRows(db,"account=?",arrayOf(account),"updated DESC LIMIT 50").map{r->
            val child=r.value.actualId?.let{read(db,"account=? AND symbol=? AND id=?",arrayOf(account,r.value.symbol,it),"updated DESC LIMIT 1").singleOrNull()?.value}
            r.copy(child=child?.takeIf{LiveAlgoReconcile.matchesChild(r.value,it)})
        }
    }
    @Synchronized fun saveAlgo(account:String,v:LiveAlgoObservation,checked:Long){
        require(account.matches(Regex("[a-f0-9]{64}"))&&checked>0)
        val db=writableDatabase;db.beginTransaction()
        try{
            val old=algoRows(db,"account=? AND symbol=? AND id=?",arrayOf(account,v.symbol,v.algoId),"updated DESC LIMIT 1").singleOrNull()
            check(LiveAlgoReconcile.accept(old?.value,v)){"Несогласованное состояние LIVE algo"}
            val cv=ContentValues().apply{
                put("account",account);put("symbol",v.symbol);put("id",v.algoId);put("client",v.clientId);put("side",v.side);put("position_side",v.positionSide);put("type",v.type);put("close_position",if(v.closePosition)1 else 0);put("reduce_only",if(v.reduceOnly)1 else 0);put("trigger_price",v.triggerPrice.toPlainString());put("status",v.status);put("actual_id",v.actualId);put("updated",v.updated);put("checked",checked)
            }
            check(db.insertWithOnConflict("algo_orders",null,cv,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun pending(account:String)=read(readableDatabase,"account=? AND status IN ('NEW','PARTIALLY_FILLED')",arrayOf(account),"checked ASC LIMIT 10")
    fun latest(account:String)=read(readableDatabase,"account=?",arrayOf(account),"updated DESC LIMIT 50")
    fun cycleTargets(r:LiveCycleRecord):Map<String,LiveJournalRow>{
        val state=r.state
        val ids=(0..2).map{state.child("t"+it)}
        return read(readableDatabase,"account=? AND symbol=? AND client IN (?,?,?)",arrayOf(r.account,state.plan.symbol,*ids.toTypedArray()),"updated DESC").groupBy{it.value.clientId}.mapNotNull{(id,rows)->rows.singleOrNull()?.let{id to it}}.toMap()
    }
    @Synchronized fun save(account:String,v:LiveOrderObservation,checked:Long){
        require(account.matches(Regex("[a-f0-9]{64}"))&&checked>0)
        val db=writableDatabase;db.beginTransaction()
        try{
            val old=read(db,"account=? AND symbol=? AND id=?",arrayOf(account,v.symbol,v.orderId),"updated DESC LIMIT 1").singleOrNull()
            check(LiveOrderReconcile.accept(old?.value,v)){"Несогласованное состояние LIVE-ордера"}
            val cv=ContentValues().apply{
                put("account",account);put("symbol",v.symbol);put("id",v.orderId);put("client",v.clientId);put("side",v.side);put("position_side",v.positionSide);put("type",v.type);put("reduce_only",if(v.reduceOnly)1 else 0);put("qty",v.quantity.toPlainString());put("executed",v.executed.toPlainString());put("status",v.status);put("updated",v.updated);put("checked",checked)
            }
            check(db.insertWithOnConflict("orders",null,cv,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
}
internal class LiveOrderObserver(private val runtime:TradingRuntime){
    private val http=OkHttpClient.Builder().callTimeout(10,TimeUnit.SECONDS).retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    private val vault=DemoVault(runtime.context,AccountEnvironment.LIVE)
    private var normalOffset=0
    private var algoOffset=0
    private fun <T> rotated(rows:List<T>,offset:Int,limit:Int):List<T>{
        if(rows.isEmpty())return emptyList()
        val start=Math.floorMod(offset,rows.size)
        return List(minOf(rows.size,limit)){rows[(start+it)%rows.size]}
    }
    private fun get(url:String,api:String?=null):JSONObject{
        val req=Request.Builder().url(url).apply{if(api!=null)header("X-MBX-APIKEY",api)}.get().build()
        check(req.url.scheme=="https"&&req.url.host==AccountEnvironment.LIVE.hostname)
        return http.newCall(req).execute().use{r->check(r.isSuccessful){"LIVE lookup HTTP "+r.code};JSONObject(checkNotNull(r.body).string())}
    }
    suspend fun run(){
        while(currentCoroutineContext().isActive){
            try{withContext(Dispatchers.IO){sync()}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){}
            delay(30_000)
        }
    }
    private fun sync(){
        if(!vault.exists())return
        val (api,secret)=vault.read()
        try{
            val account=demoFingerprint(api)
            val observed=runtime.liveObserver.state.value
            LiveOrderJournal(runtime.context).use{db->
                val pending=db.pending(account).map{it.value.symbol to it.value.orderId}
                val snapshot=observed.snapshot?.takeIf{observed.account==account&&observed.error==null&&System.currentTimeMillis()-it.received in 0..30_000L}
                val open=snapshot?.orders.orEmpty().filter{!it.conditional}.map{it.symbol to it.id}
                val requests=(rotated(pending,normalOffset,5)+rotated(open,normalOffset,5)).distinct()
                val algoPending=db.pendingAlgo(account).map{Triple(it.value.symbol,it.value.algoId,it.value.clientId)}
                val algoOpen=snapshot?.conditionalOrders.orEmpty().filter{it.conditional}.map{Triple(it.symbol,it.id,it.clientId)}
                val algos=(rotated(algoPending,algoOffset,5)+rotated(algoOpen,algoOffset,5)).distinct()
                normalOffset=if(normalOffset>Int.MAX_VALUE-5)0 else normalOffset+5
                algoOffset=if(algoOffset>Int.MAX_VALUE-5)0 else algoOffset+5
                if(requests.isEmpty()&&algos.isEmpty())return
                val server=get(AccountEnvironment.LIVE.host+"/fapi/v1/time").getLong("serverTime")
                val anchor=SystemClock.elapsedRealtime()
                fun sameKey(){
                    val current=vault.read()
                    try{check(current.first==api&&current.second.contentEquals(secret))}finally{current.second.fill(0)}
                }
                fun normal(symbol:String,id:String,algo:LiveAlgoObservation?=null){
                    val now=server+SystemClock.elapsedRealtime()-anchor
                    val j=get(LiveOrderReconcile.lookup(symbol,id,now,secret,BinanceSigning::signature),api)
                    val v=LiveOrderObservation(j.getString("symbol"),j.getString("orderId"),j.getString("clientOrderId"),j.getString("side"),j.getString("positionSide"),j.getString("type"),j.getBoolean("reduceOnly"),j.getString("origQty").toBigDecimal(),j.getString("executedQty").toBigDecimal(),j.getString("status"),j.getLong("updateTime"))
                    check(v.symbol==symbol&&v.orderId==id&&v.updated<=now+30_000L)
                    if(algo!=null)check(LiveAlgoReconcile.matchesChild(algo,v))
                    sameKey();db.save(account,v,System.currentTimeMillis())
                    if(algo!=null&&algo.type=="STOP_MARKET"&&v.executed.signum()>0&&v.terminal){
                        val cycle=LiveCycleDb(runtime.context).use{it.latest(account)}.firstOrNull{r->r.state.plan.symbol==symbol&&algo.clientId in (0..2).map{r.state.child("s"+it)}}
                        if(cycle!=null&&System.currentTimeMillis()-v.updated in 0..15*60_000L)
                            TradingAlerts.once(runtime.context,AlertGroup.LIVE,AlertType.SL,symbol,"SL: подтверждено исполнение "+v.executed.toPlainString(),cycle.state.plan.signal,"live-sl-fill:"+account+":"+algo.clientId)
                    }
                }
                for((symbol,id) in requests){
                    try{normal(symbol,id)}catch(e:CancellationException){throw e}catch(_:Exception){}
                }
                var childBudget=5
                for((symbol,id,client) in algos){
                    try{
                        val now=server+SystemClock.elapsedRealtime()-anchor
                        val j=get(LiveAlgoReconcile.lookup(client,now,secret,BinanceSigning::signature),api)
                        check(j.getString("algoType")=="CONDITIONAL")
                        val actual=j.optString("actualOrderId","").takeUnless{it.isBlank()||it=="0"||it=="null"}
                        val v=LiveAlgoObservation(j.getString("symbol"),j.getString("algoId"),j.getString("clientAlgoId"),j.getString("side"),j.getString("positionSide"),j.getString("orderType"),j.getBoolean("closePosition"),j.getBoolean("reduceOnly"),j.getString("triggerPrice").toBigDecimal(),j.getString("algoStatus"),actual,j.getLong("updateTime"))
                        check(v.symbol==symbol&&v.algoId==id&&v.clientId==client&&v.updated<=now+30_000L)
                        sameKey();db.saveAlgo(account,v,System.currentTimeMillis())
                        if(actual!=null&&childBudget>0){childBudget--;normal(symbol,actual,v)}
                    }catch(e:CancellationException){throw e}catch(_:Exception){/* Retain last confirmed state. */}
                }
            }
        }finally{secret.fill(0)}
    }
}
@Composable internal fun LiveOrderJournalPanel(context:Context,account:String){
    var expanded by remember{mutableStateOf(false)}
    var rows by remember(account){mutableStateOf<List<LiveJournalRow>>(emptyList())}
    var algos by remember(account){mutableStateOf<List<LiveAlgoRow>>(emptyList())}
    var error by remember(account){mutableStateOf<String?>(null)}
    LaunchedEffect(expanded,account){
        if(!expanded||account.isBlank())return@LaunchedEffect
        while(true){
            try{
                val data=withContext(Dispatchers.IO){LiveOrderJournal(context).use{it.latest(account) to it.latestAlgo(account)}}
                rows=data.first;algos=data.second;error=null
            }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message;rows=emptyList();algos=emptyList()}
            delay(5000)
        }
    }
    CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Text("LIVE · Сверка ордеров",style=MaterialTheme.typography.titleMedium)
        Text("Последнее подтверждение Binance. Не означает владение ордером или закрытие позиции.",style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть" else "Открыть сверку")}
        if(expanded){
            error?.let{Text(it,color=Amber)}
            if(account.isBlank())Text("Подключите LIVE и запустите наблюдение.")
            else if(rows.isEmpty()&&algos.isEmpty())CoreListSection("Журнал ордеров","",0,"layers","Подтверждённых записей пока нет.")
            if(algos.isNotEmpty())Text("Условные ордера · SL / TP",style=MaterialTheme.typography.titleSmall)
            algos.forEach{r->
                val v=r.value
                HorizontalDivider()
                Text(v.symbol+" · "+v.type+" · "+v.status,style=MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    StatValue("Триггер",v.triggerPrice.toPlainString(),Modifier.weight(1f))
                    StatValue("Режим",if(v.closePosition)"Вся позиция" else if(v.reduceOnly)"Reduce-only" else "Обычный",Modifier.weight(1f))
                }
                Text("Algo "+v.algoId+" · "+java.util.Date(r.checked),style=MaterialTheme.typography.labelSmall)
                val child=r.child
                if(child!=null)Text("Исполнение: "+child.status+" · "+child.executed.toPlainString()+" / "+child.quantity.toPlainString())
                else if(v.actualId!=null)Text("Сработал · исполнение ещё не подтверждено",color=Amber)
                else Text("Связанное исполнение отсутствует",style=MaterialTheme.typography.labelSmall)
            }
            if(rows.isNotEmpty())Text("Обычные ордера",style=MaterialTheme.typography.titleSmall)
            rows.forEach{r->
                val v=r.value
                HorizontalDivider()
                Text(v.symbol+" · "+v.side+" · "+v.status,style=MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    StatValue("Исполнено",v.executed.toPlainString(),Modifier.weight(1f))
                    StatValue("Объём",v.quantity.toPlainString(),Modifier.weight(1f))
                }
                if(v.quantity.signum()>0)LinearProgressIndicator(progress={ (v.executed.toDouble()/v.quantity.toDouble()).toFloat().coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth().height(5.dp),color=CoreLightBlue,trackColor=CoreBorder)
                Text("Order "+v.orderId+" · "+java.util.Date(r.checked),style=MaterialTheme.typography.labelSmall)
                if(!v.terminal)Text("Состояние требует актуальной сверки.",color=Amber,style=MaterialTheme.typography.labelSmall)
            }
        }
    }}
}
