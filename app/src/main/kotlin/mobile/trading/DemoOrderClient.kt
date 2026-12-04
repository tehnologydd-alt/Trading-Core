package mobile.trading

import android.content.Context
import core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class DemoIntent(val id:String,val symbol:String,val account:String,val status:String="UNKNOWN",val executed:String="0",val exchangeId:String="",val detail:String="Записан перед отправкой",val side:String="",val quantity:String="",val price:String="")
internal class DemoIntentJournal(private val context:Context){
    private val prefs=context.getSharedPreferences("demo_order_journal",Context.MODE_PRIVATE)
    fun read():DemoIntent?=prefs.getString("intent",null)?.let{raw->
        val j=JSONObject(raw)
        DemoIntent(j.getString("id"),j.getString("symbol"),j.getString("account"),j.getString("status"),j.getString("executed"),j.getString("exchangeId"),j.getString("detail"),j.optString("side"),j.optString("quantity"),j.optString("price"))
    }
    internal fun restoreTerminal(i:DemoIntent?){
        check(read()?.let{DemoOrderProtocol.terminal(it.status)}!=false)
        check(i==null||DemoOrderProtocol.terminal(i.status))
        if(i==null)check(prefs.edit().remove("intent").commit())else save(i)
    }
    fun save(i:DemoIntent){
        val previous=read()
        check(prefs.edit().putString("intent",JSONObject().put("id",i.id).put("symbol",i.symbol).put("account",i.account).put("status",i.status).put("executed",i.executed).put("exchangeId",i.exchangeId).put("detail",i.detail).put("side",i.side).put("quantity",i.quantity).put("price",i.price).toString()).commit()){"Не удалось сохранить журнал DEMO"}
        if(previous?.id==i.id&&i.executed.toBigDecimalOrNull()?.signum()==1&&i.status in setOf("FILLED","PARTIALLY_FILLED")&&previous.status!=i.status)
            TradingAlerts.once(context,AlertGroup.DEMO,AlertType.ENTRY,i.symbol,"Ручной ордер DEMO: "+i.status+" · исполнено "+i.executed,null,"demo-manual:"+i.id+":"+i.status)
    }
}
/** All writes are hardwired to test environment. No automatic resend. */
internal class DemoOrderClient(context:Context,private val journal:DemoIntentJournal){
    private val vault=DemoVault(context.applicationContext,AccountEnvironment.DEMO)
    private val auto=DemoAutoStore(context.applicationContext)
    private val operationLock=DemoExecutionLock
    private val http=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    private fun fingerprint(api:String)=MessageDigest.getInstance("SHA-256").digest(api.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun request(method:String,path:String,query:String="",api:String?=null):String{
        require(path in setOf("/fapi/v1/time","/fapi/v1/exchangeInfo","/fapi/v1/positionSide/dual",DemoOrderProtocol.PATH))
        require(method=="GET" || (path==DemoOrderProtocol.PATH && method in setOf("POST","DELETE")))
        val url=DemoOrderProtocol.HOST+path+if(query.isNotEmpty()&&method!="POST")"?"+query else ""
        val b=Request.Builder().url(url)
        if(api!=null)b.header("X-MBX-APIKEY",api)
        if(method=="POST")b.post(query.toRequestBody("application/x-www-form-urlencoded".toMediaType())) else if(method=="DELETE")b.delete() else b.get()
        return try{http.newCall(b.build()).execute().use{r->
            val body=r.body?.string()?:error("Пустой ответ")
            if(!r.isSuccessful){val code=runCatching{JSONObject(body).optInt("code")}.getOrDefault(0);error("DEMO HTTP "+r.code+" · Binance "+code)}
            body
        }}catch(e:java.io.IOException){error("Сеть DEMO: "+e.javaClass.simpleName)}
    }
    private fun serverTime()=JSONObject(request("GET","/fapi/v1/time")).getLong("serverTime")
    private fun readRules(symbol:String):DemoSymbolRules{
        val list=JSONObject(request("GET","/fapi/v1/exchangeInfo")).getJSONArray("symbols")
        val s=(0 until list.length()).map{list.getJSONObject(it)}.firstOrNull{it.getString("symbol")==symbol}?:error("Инструмент отсутствует в DEMO")
        check(s.getString("status")=="TRADING" && s.getString("contractType")=="PERPETUAL" && s.getString("marginAsset")=="USDT"){"Контракт недоступен"}
        val fs=s.getJSONArray("filters")
        fun filter(type:String)=(0 until fs.length()).map{fs.getJSONObject(it)}.firstOrNull{it.getString("filterType")==type}?:error("Нет фильтра "+type)
        val l=filter("LOT_SIZE");val p=filter("PRICE_FILTER");val n=filter("MIN_NOTIONAL")
        fun num(j:JSONObject,k:String)=BigDecimal(j.getString(k))
        return DemoSymbolRules(num(l,"minQty"),num(l,"maxQty"),num(l,"stepSize"),num(p,"minPrice"),num(p,"maxPrice"),num(p,"tickSize"),num(n,"notional"))
    }
    private fun verifyOneWay(api:String,key:ByteArray){
        val q="timestamp="+serverTime()+"&recvWindow=5000"
        val mode=JSONObject(request("GET","/fapi/v1/positionSide/dual",q+"&signature="+DemoProtocol.hmac(key,q),api))
        check(!mode.getBoolean("dualSidePosition")){"Первый DEMO-контур поддерживает только One-way; режим счёта не изменяется"}
    }
    private fun record(i:DemoIntent,body:String):DemoIntent{
        val j=JSONObject(body)
        check(j.getString("clientOrderId")==i.id && j.getString("symbol")==i.symbol){"Ответ не соответствует намерению"}
        return i.copy(status=j.getString("status"),executed=j.getString("executedQty"),exchangeId=j.getString("orderId"),detail="Статус подтверждён Binance").also(journal::save)
    }
    suspend fun submit(d:DemoLimitDraft):DemoIntent=withContext(Dispatchers.IO){ synchronized(operationLock){
        val (api,key)=vault.read()
        try{
            check(!auto.enabled()&&!auto.active()){"Сначала выключите авто DEMO и завершите цикл"}
            val old=journal.read()
            check(old==null || DemoOrderProtocol.terminal(old.status)){"Сначала проверьте предыдущий ордер"}
            readRules(d.symbol).validate(d)
            verifyOneWay(api,key)
            val i=DemoIntent("tc-"+UUID.randomUUID().toString().replace("-",""),d.symbol,fingerprint(api),side=d.side,quantity=d.quantity.toPlainString(),price=d.price.toPlainString())
            val query=DemoOrderProtocol.signedCreate(d,i.id,serverTime(),key)
            journal.save(i)
            // UNKNOWN is durable even if process dies between HTTP and parsing response.
            record(i,request("POST",DemoOrderProtocol.PATH,query,api))
        }finally{key.fill(0)}
    } }
    suspend fun reconcile(cancel:Boolean=false):DemoIntent=withContext(Dispatchers.IO){ synchronized(operationLock){
        val i=checkNotNull(journal.read()){"Нет сохранённого ордера"}
        val (api,key)=vault.read()
        try{
            check(i.account==fingerprint(api)){"Подключён другой API-ключ; нужен исходный ключ"}
            check(!cancel || !DemoOrderProtocol.terminal(i.status)){"Ордер завершён"}
            val q=DemoOrderProtocol.signedLookup(i.symbol,i.id,serverTime(),key)
            record(i,request(if(cancel)"DELETE" else "GET",DemoOrderProtocol.PATH,q,api))
        }finally{key.fill(0)}
    } }
}
