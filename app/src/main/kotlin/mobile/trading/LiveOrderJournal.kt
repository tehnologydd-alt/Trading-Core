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
internal class LiveOrderJournal(context:Context):SQLiteOpenHelper(context.applicationContext,"live_order_journal.db",null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE orders (account TEXT NOT NULL,symbol TEXT NOT NULL,id TEXT NOT NULL,client TEXT NOT NULL,side TEXT NOT NULL,position_side TEXT NOT NULL,type TEXT NOT NULL,reduce_only INTEGER NOT NULL,qty TEXT NOT NULL,executed TEXT NOT NULL,status TEXT NOT NULL,updated INTEGER NOT NULL,checked INTEGER NOT NULL,PRIMARY KEY(account,symbol,id))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported migration")
    private fun read(db:SQLiteDatabase,where:String,args:Array<String>,order:String):List<LiveJournalRow>{
        return db.rawQuery("SELECT symbol,id,client,side,position_side,type,reduce_only,qty,executed,status,updated,checked FROM orders WHERE "+where+" ORDER BY "+order,args).use{c->buildList{
            while(c.moveToNext())add(LiveJournalRow(LiveOrderObservation(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getInt(6)!=0,c.getString(7).toBigDecimal(),c.getString(8).toBigDecimal(),c.getString(9),c.getLong(10)),c.getLong(11)))
        }}
    }
    fun pending(account:String)=read(readableDatabase,"account=? AND status IN ('NEW','PARTIALLY_FILLED')",arrayOf(account),"checked ASC LIMIT 10")
    fun latest(account:String)=read(readableDatabase,"account=?",arrayOf(account),"updated DESC LIMIT 50")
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
                val requests=(pending+open).distinct().take(10)
                if(requests.isEmpty())return
                val server=get(AccountEnvironment.LIVE.host+"/fapi/v1/time").getLong("serverTime")
                val anchor=SystemClock.elapsedRealtime()
                for((symbol,id) in requests){
                    try{
                        val now=server+SystemClock.elapsedRealtime()-anchor
                        val j=get(LiveOrderReconcile.lookup(symbol,id,now,secret),api)
                        val v=LiveOrderObservation(j.getString("symbol"),j.getString("orderId"),j.getString("clientOrderId"),j.getString("side"),j.getString("positionSide"),j.getString("type"),j.getBoolean("reduceOnly"),j.getString("origQty").toBigDecimal(),j.getString("executedQty").toBigDecimal(),j.getString("status"),j.getLong("updateTime"))
                        check(v.symbol==symbol&&v.orderId==id&&v.updated<=now+30_000L)
                        val current=vault.read()
                        try{check(current.first==api&&current.second.contentEquals(secret))}finally{current.second.fill(0)}
                        db.save(account,v,System.currentTimeMillis())
                    }catch(e:CancellationException){throw e}catch(_:Exception){/* Leave last confirmed state intact. */}
                }
            }
        }finally{secret.fill(0)}
    }
}
@Composable internal fun LiveOrderJournalPanel(context:Context,account:String){
    var expanded by remember{mutableStateOf(false)}
    var rows by remember(account){mutableStateOf<List<LiveJournalRow>>(emptyList())}
    var error by remember(account){mutableStateOf<String?>(null)}
    LaunchedEffect(expanded,account){
        if(!expanded||account.isBlank())return@LaunchedEffect
        while(true){
            try{rows=withContext(Dispatchers.IO){LiveOrderJournal(context).use{it.latest(account)}};error=null}
            catch(e:CancellationException){throw e}catch(e:Exception){error=e.message;rows=emptyList()}
            delay(5000)
        }
    }
    Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Text("LIVE · Сверка ордеров",style=MaterialTheme.typography.titleMedium)
        Text("Последнее подтверждение Binance. Не означает владение ордером или закрытие позиции.",style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть" else "Открыть сверку")}
        if(expanded){
            error?.let{Text(it,color=Amber)}
            if(account.isBlank())Text("Подключите LIVE и запустите наблюдение.")
            else if(rows.isEmpty())Text("Подтверждённых записей пока нет.")
            rows.forEach{r->
                val v=r.value
                HorizontalDivider()
                Text(v.symbol+" · "+v.side+" · "+v.status,style=MaterialTheme.typography.titleSmall)
                Text("Исполнено "+v.executed.toPlainString()+" / "+v.quantity.toPlainString())
                Text("Order "+v.orderId+" · "+java.util.Date(r.checked),style=MaterialTheme.typography.labelSmall)
                if(!v.terminal)Text("Состояние требует актуальной сверки.",color=Amber,style=MaterialTheme.typography.labelSmall)
            }
        }
    }}
}
