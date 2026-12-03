package mobile.trading

import android.os.SystemClock
import core.AccountEnvironment
import core.ExchangeTopQuote
import core.TimedTopQuote
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private val streamHttp=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS)
    .readTimeout(0,TimeUnit.SECONDS).pingInterval(20,TimeUnit.SECONDS)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
private val streamRest=OkHttpClient.Builder().callTimeout(12,TimeUnit.SECONDS)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
private fun wsHost(env:AccountEnvironment)=if(env==AccountEnvironment.DEMO)"wss://demo-fstream.binance.com" else "wss://fstream.binance.com"
private fun rest(env:AccountEnvironment,path:String,method:String="GET",api:String?=null):JSONObject{
    require(path in setOf("/fapi/v1/time","/fapi/v1/listenKey"))
    require((path=="/fapi/v1/time"&&method=="GET"&&api==null)||(path=="/fapi/v1/listenKey"&&method in setOf("POST","PUT")&&api!=null))
    val b=Request.Builder().url(env.host+path)
    if(api!=null)b.header("X-MBX-APIKEY",api)
    if(method=="POST")b.post("".toRequestBody())else if(method=="PUT")b.put("".toRequestBody())else b.get()
    return streamRest.newCall(b.build()).execute().use{r->
        if(!r.isSuccessful)error("HTTP "+r.code+" · Binance "+runCatching{JSONObject(r.body?.string().orEmpty()).optInt("code")}.getOrDefault(0))
        JSONObject(r.body?.string().orEmpty())
    }
}
internal data class BookStreamState(val quotes:Map<String,TimedTopQuote> = emptyMap(),val connected:Boolean=false,val detail:String="REST")
/** Quotes are display-only. Per-session update IDs and exchange clock reject stale/reordered data.
 * Do not log URL, payload or listen key. */
internal class ExchangeBookStream(private val env:AccountEnvironment){
    private val mutable=MutableStateFlow(BookStreamState())
    val state=mutable.asStateFlow()
    suspend fun run(symbols:Set<String>){
        require(symbols.size<=20&&symbols.all{it.matches(Regex("[A-Z0-9]{1,20}USDT"))})
        mutable.value=BookStreamState()
        if(symbols.isEmpty())return
        var backoff=1000L
        var legacy=false
        try{
            while(currentCoroutineContext().isActive){
                var ws:WebSocket?=null
                val ended=AtomicBoolean(false)
                val opened=AtomicBoolean(false)
                val lock=Any()
                val latest=mutableMapOf<String,TimedTopQuote>()
                val sessionStart=SystemClock.elapsedRealtime()
                try{
                    val before=SystemClock.elapsedRealtime()
                    val server=withContext(Dispatchers.IO){rest(env,"/fapi/v1/time").getLong("serverTime")}
                    val after=SystemClock.elapsedRealtime()
                    check(after-before<=2000){"Синхронизация часов"}
                    val anchor=(before+after)/2
                    val streams=symbols.sorted().joinToString("/"){it.lowercase(Locale.US)+"@bookTicker"}
                    val route=if(env==AccountEnvironment.DEMO&&legacy)"/stream" else "/public/stream"
                    ws=streamHttp.newWebSocket(Request.Builder().url(wsHost(env)+route+"?streams="+streams).build(),object:WebSocketListener(){
                        override fun onOpen(webSocket:WebSocket,response:Response){opened.set(true)}
                        override fun onMessage(webSocket:WebSocket,text:String){
                            if(ended.get())return
                            try{
                                val root=JSONObject(text);val j=root.optJSONObject("data")?:root
                                val symbol=j.getString("s");if(symbol !in symbols)return
                                if(j.optString("e")!="bookTicker")return
                                val q=ExchangeTopQuote(j.getString("b").toBigDecimal(),j.getString("B").toBigDecimal(),j.getString("a").toBigDecimal(),j.getString("A").toBigDecimal(),j.optLong("E",j.optLong("T",0)))
                                val elapsed=SystemClock.elapsedRealtime()
                                val timed=TimedTopQuote(q,elapsed,server+elapsed-anchor-q.time,j.getLong("u"))
                                if(timed.updateId<=0||!timed.fresh(elapsed))return
                                synchronized(lock){if(timed.follows(latest[symbol]))latest[symbol]=timed}
                            }catch(_:Exception){}
                        }
                        override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?){ended.set(true)}
                        override fun onClosed(webSocket:WebSocket,code:Int,reason:String){ended.set(true)}
                        override fun onClosing(webSocket:WebSocket,code:Int,reason:String){ended.set(true);webSocket.close(1000,null)}
                    })
                    while(!ended.get()&&currentCoroutineContext().isActive){
                        val now=SystemClock.elapsedRealtime()
                        val quotes=synchronized(lock){latest.filterValues{it.fresh(now)}}
                        mutable.value=BookStreamState(quotes,opened.get(),if(quotes.isNotEmpty())"WebSocket" else "Ожидание свежего стакана")
                        if(now-sessionStart>20_000&&quotes.isEmpty())break
                        if(now-sessionStart>30*60_000)break // renew time sample and connection
                        delay(250)
                    }
                }catch(e:CancellationException){throw e}catch(_:Exception){}
                finally{ended.set(true);ws?.cancel();mutable.value=BookStreamState(detail="Переподключение · REST")}
                if(SystemClock.elapsedRealtime()-sessionStart>60_000)backoff=1000
                else {backoff=(backoff*2).coerceAtMost(30_000);legacy=!legacy}
                delay(backoff)
            }
        }finally{mutable.value=BookStreamState(detail="REST")}
    }
}

/** Private DEMO events invalidate the REST snapshot, never fabricate a fill.
 * The listen key stays in memory. No DELETE: another client may share the stream. */
internal class DemoPrivateStream(private val vault:DemoVault,private val env:AccountEnvironment,private val orders:PrivateOrderCache,private val wake:()->Unit){
    private val mutable=MutableStateFlow("REST · ожидание подключения")
    val status=mutable.asStateFlow()
    suspend fun run(){
        var backoff=2000L
        var legacy=false
        try{
            while(currentCoroutineContext().isActive){
                if(!vault.exists()){mutable.value="REST · нет подключения";delay(5000);continue}
                var ws:WebSocket?=null
                val ended=AtomicBoolean(false)
                val opened=AtomicBoolean(false)
                val started=SystemClock.elapsedRealtime()
                var token=0L
                try{
                    val api=withContext(Dispatchers.IO){val pair=vault.read();try{pair.first}finally{pair.second.fill(0)}}
                    val key=withContext(Dispatchers.IO){rest(env,"/fapi/v1/listenKey","POST",api).getString("listenKey")}
                    token=orders.begin(demoFingerprint(api))
                    val sessionToken=token
                    require(key.matches(Regex("[A-Za-z0-9_-]{16,256}")))
                    val route=if(env==AccountEnvironment.DEMO&&legacy)"/ws/" else "/private/ws/"
                    ws=streamHttp.newWebSocket(Request.Builder().url(wsHost(env)+route+key).build(),object:WebSocketListener(){
                        override fun onOpen(webSocket:WebSocket,response:Response){if(!ended.get()){opened.set(true);wake()}}
                        override fun onMessage(webSocket:WebSocket,text:String){
                            if(ended.get())return
                            try{
                                val root=JSONObject(text);val j=root.optJSONObject("data")?:root
                                when(j.optString("e")){
                                    "listenKeyExpired"->{ended.set(true);orders.end(sessionToken);wake();webSocket.cancel()}
                                    "ORDER_TRADE_UPDATE"->{try{if(opened.get())orders.accept(sessionToken,j)}finally{wake()}}
                                    "ACCOUNT_UPDATE","ALGO_UPDATE","CONDITIONAL_ORDER_TRIGGER_REJECT","ACCOUNT_CONFIG_UPDATE","TRADE_LITE"->wake()
                                }
                            }catch(_:Exception){}
                        }
                        override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?){ended.set(true);orders.end(sessionToken);wake()}
                        override fun onClosed(webSocket:WebSocket,code:Int,reason:String){ended.set(true);orders.end(sessionToken);wake()}
                        override fun onClosing(webSocket:WebSocket,code:Int,reason:String){ended.set(true);orders.end(sessionToken);webSocket.close(1000,null);wake()}
                    })
                    var renewal=started
                    while(!ended.get()&&currentCoroutineContext().isActive){
                        val now=SystemClock.elapsedRealtime()
                        mutable.value=if(opened.get())"Приватный WS подключён · REST-сверка" else "Подключение приватного WS"
                        if(!opened.get()&&now-started>20_000)break
                        val current=withContext(Dispatchers.IO){if(!vault.exists())null else vault.read().let{try{it.first}finally{it.second.fill(0)}}}
                        if(current!=api)break
                        if(now-renewal>=25*60_000L){
                            withContext(Dispatchers.IO){rest(env,"/fapi/v1/listenKey","PUT",api)}
                            renewal=now
                        }
                        if(now-started>=23*60*60_000L)break
                        delay(5000)
                    }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){mutable.value="Приватный WS: "+(if(e is IllegalStateException)e.message?.take(100) else e.javaClass.simpleName)}
                finally{ended.set(true);if(token!=0L)orders.end(token);ws?.cancel();wake()}
                if(SystemClock.elapsedRealtime()-started>60_000)backoff=2000
                else{backoff=(backoff*2).coerceAtMost(60_000);legacy=!legacy}
                mutable.value="Переподключение приватного WS · REST"
                delay(backoff)
            }
        }finally{mutable.value="Приватный WS остановлен · REST"}
    }
}
