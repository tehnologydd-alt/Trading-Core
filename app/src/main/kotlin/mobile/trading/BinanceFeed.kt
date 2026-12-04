package mobile.trading

import core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import android.os.SystemClock

data class FeedStatus(val message: String = "Остановлен", val symbol: String = "BTCUSDT", val price: Double? = null, val flow: Flow? = null, val bars: Int = 0, val phase: Phase? = null, val reason: String = "", val candles: List<Candle> = emptyList(), val tradeAge:Long?=null, val depthAge:Long?=null, val reconnects:Int=0, val lastError:String?=null, val sampledElapsedMs:Long?=null,val environment:AccountEnvironment=AccountEnvironment.LIVE,val executionBook:BookSnapshot?=null,val marketEventAge:Long?=null)
/** Foreground-only public USD-M data; no keys, no order submission. */
class BinanceFeed(private val tracker: ForecastTracker,private val environment:AccountEnvironment=AccountEnvironment.LIVE) {
    private val client=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS).pingInterval(20,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private val mutable=MutableStateFlow(FeedStatus(environment=environment)); val status=mutable.asStateFlow()
    private fun rest(path: String): String = client.newCall(Request.Builder().url(environment.host+path).build()).execute().use { r -> check(r.isSuccessful) { "HTTP ${r.code}" }; checkNotNull(r.body).string() }

    private fun symbolRules(symbol:String):VirtualSymbolRules{
        val rows=JSONObject(rest("/fapi/v1/exchangeInfo")).getJSONArray("symbols")
        val s=(0 until rows.length()).map{rows.getJSONObject(it)}.single{it.getString("symbol")==symbol}
        check(s.getString("status")=="TRADING"&&s.getString("contractType")=="PERPETUAL"&&s.getString("quoteAsset")=="USDT")
        val f=s.getJSONArray("filters")
        val by=(0 until f.length()).map{f.getJSONObject(it)}.associateBy{it.getString("filterType")}
        fun d(type:String,key:String)=checkNotNull(by[type]).getString(key).toBigDecimal()
        return VirtualSymbolRules(d("PRICE_FILTER","tickSize"),d("PRICE_FILTER","minPrice"),d("PRICE_FILTER","maxPrice"),
            d("LOT_SIZE","stepSize"),d("LOT_SIZE","minQty"),d("LOT_SIZE","maxQty"),
            d("MARKET_LOT_SIZE","stepSize"),d("MARKET_LOT_SIZE","minQty"),d("MARKET_LOT_SIZE","maxQty"),
            d("MIN_NOTIONAL","notional"))
    }
    private fun levels(a: JSONArray)=List(a.length()) { i -> a.getJSONArray(i).let { Level(it.getDouble(0),it.getDouble(1)) } }
    suspend fun run(symbol: String) = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT")))
        var delayMs=1000L; var reconnects=0; var lastError:String?=null
        try { while(isActive) {
            mutable.value=mutable.value.copy(message="Подключение",symbol=symbol,price=null,flow=null,tradeAge=null,depthAge=null,reconnects=reconnects,lastError=lastError,sampledElapsedMs=null,executionBook=null,marketEventAge=null)
            val connectedAt=SystemClock.elapsedRealtime()
            try { tracker.gap(System.currentTimeMillis(),symbol); session(symbol,reconnects,lastError); delayMs=1000 }
            catch(e: TimeoutCancellationException) { if(SystemClock.elapsedRealtime()-connectedAt>=60_000)delayMs=1000; reconnects++; lastError="TIMEOUT"; mutable.value=mutable.value.copy(message="Тайм-аут потока",price=null,flow=null,tradeAge=null,depthAge=null,reconnects=reconnects,lastError=lastError,sampledElapsedMs=null,executionBook=null,marketEventAge=null); delay(delayMs); delayMs=(delayMs*2).coerceAtMost(30_000) }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { if(SystemClock.elapsedRealtime()-connectedAt>=60_000)delayMs=1000; reconnects++; lastError=e.message?.take(100)?:e.javaClass.simpleName; mutable.value=mutable.value.copy(message="Переподключение",price=null,flow=null,tradeAge=null,depthAge=null,reconnects=reconnects,lastError=lastError,sampledElapsedMs=null,executionBook=null,marketEventAge=null); delay(delayMs); delayMs=(delayMs*2).coerceAtMost(30_000) }
        } } finally { mutable.value=FeedStatus(symbol=symbol,environment=environment); tracker.gap(System.currentTimeMillis(),symbol) }
    }
    private suspend fun session(symbol: String,reconnects:Int,lastError:String?):Unit = coroutineScope {
        val before=SystemClock.elapsedRealtime()
        val server=JSONObject(rest("/fapi/v1/time")).getLong("serverTime")
        val clock=ExchangeClock.sample(server,before,SystemClock.elapsedRealtime())
        fun now()=clock.now(SystemClock.elapsedRealtime())
        // Refresh public symbol filters at each session start. No new virtual order without them.
        val rules=if(environment==AccountEnvironment.LIVE)try{symbolRules(symbol)}catch(_:Exception){null}else null
        val inbox=Channel<String>(4096)
        val lower=symbol.lowercase(java.util.Locale.ROOT)
        fun connect(url: String)=client.newWebSocket(Request.Builder().url(url).build(),object: WebSocketListener() {
            override fun onMessage(ws: WebSocket,text: String) { if(inbox.trySend(text).isFailure) { inbox.close(IllegalStateException("STREAM_OVERFLOW")); ws.cancel() } }
            override fun onFailure(ws: WebSocket,t: Throwable,response: Response?) { inbox.close(t) }
            override fun onClosed(ws: WebSocket,code: Int,reason: String) { inbox.close(IllegalStateException("WS $code")) }
            override fun onClosing(ws: WebSocket,code: Int,reason: String) { inbox.close(IllegalStateException("WS $code")); ws.close(code,null) }
        })
        val legacy=environment==AccountEnvironment.DEMO&&reconnects%2==1
        val depthRoute=if(legacy)"/ws/" else "/public/ws/"
        val marketRoute=if(legacy)"/stream" else "/market/stream"
        val depth=connect(environment.wsHost+depthRoute+lower+"@depth20@100ms")
        val market=connect(environment.wsHost+marketRoute+"?streams="+lower+"@aggTrade/"+lower+"@kline_1m")
        try {
            val book=TopBook(); val trades=TradeWindow(); val bars=sortedMapOf<Long,Candle>(); val core=MarketCore()
            val loadedAt=now()
            val history=JSONArray(rest("/fapi/v1/klines?symbol=$symbol&interval=1m&limit=121"))
            for(i in 0 until history.length()) { val k=history.getJSONArray(i); val end=k.getLong(6); if(end<loadedAt) bars[end]=Candle(end,k.getDouble(1),k.getDouble(2),k.getDouble(3),k.getDouble(4)) }
            var lastMarketEvent=0L
            fun consume(e: JSONObject) {
                check(e.getString("s")==symbol)
                val type=e.getString("e")
                if(type=="aggTrade"||type=="kline") {
                    val event=e.getLong("E")
                    if(now()-event in -3000L..60_000L) lastMarketEvent=maxOf(lastMarketEvent,event)
                }
                when(type) {
                    "depthUpdate" -> book.update(BookSnapshot(e.getLong("u"),e.getLong("E"),levels(e.getJSONArray("b")),levels(e.getJSONArray("a"))))
                    "aggTrade" -> {
                        val tick=MarketTrade(e.getLong("a"),e.getLong("T"),e.getDouble("p"),e.getDouble("q"),e.getBoolean("m"))
                        val previous=trades.latest()
                        if(previous!=null && tick.id>previous.id+1) error("TRADE_SEQUENCE_GAP")
                        trades.add(tick)
                        if((previous==null || tick.id>previous.id) && now()-tick.time in 0..5000) tracker.onTrade(symbol,tick,if(environment==AccountEnvironment.LIVE&&rules==null)null else book.snapshot(now()),now(),rules)
                    }
                    "kline" -> { val k=e.getJSONObject("k"); if(k.getBoolean("x")) { val t=k.getLong("T"); bars[t]=Candle(t,k.getDouble("o"),k.getDouble("h"),k.getDouble("l"),k.getDouble("c")); while(bars.size>120) bars.remove(bars.firstKey()) } }
                }
            }
            var lastUi=0L
            var recovered=false
            var lastBookId=0L
            val initializedAt=now()
            while(isActive) {
                val raw=withTimeoutOrNull(500) { JSONObject(inbox.receive()) }; if(raw!=null) consume(raw.optJSONObject("data")?:raw)
                val now=now()
                if(now-lastUi>=500) {
                    val depthAge=book.time.takeIf{it>0}?.let{now-it}
                    val marketAge=lastMarketEvent.takeIf{it>0}?.let{now-it}
                    FeedWatchdog.reconnectReason(now-initializedAt,depthAge,marketAge)?.let{error(it)}
                    val snapshot=book.snapshot(now)
                    if(environment==AccountEnvironment.LIVE&&snapshot!=null&&snapshot.id>lastBookId){tracker.onBook(symbol,snapshot,now);lastBookId=snapshot.id}
                    val b=book.totals(now); val t=trades.totals(now); val latest=trades.latest()
                    val tradeAge=latest?.let{now-it.time}
                    val tradeFresh=FeedWatchdog.tradeFresh(tradeAge)
                    val flow=if(b!=null && t!=null && latest!=null && tradeFresh && kotlin.math.abs(book.time-latest.time)<=2000) OrderFlow.calculate(minOf(book.time,latest.time),b.first,b.second,t.first,t.second) else null
                    if(!recovered && flow!=null && latest!=null && now-latest.time in 0..2000) { recovered=tracker.recoverPaper(symbol,latest) }
                    val analysis=core.analyze(symbol,60_000,bars.values.toList(),flow,now)
                    analysis.candidates.forEach { c ->
                        if(environment==AccountEnvironment.LIVE){rules?.normalize(c)?.let{tracker.publish(it.copy(id=BookExecution.PREFIX+c.id),now)}}
                        else tracker.publish(c.copy(id=environment.forecastId(c.id)),now)
                    }
                    val message=when {
                        flow!=null -> "Синхронизирован"
                        b==null -> "Стакан не готов или устарел"
                        !FeedWatchdog.marketFresh(marketAge) -> "Ожидание рыночного потока"
                        !tradeFresh -> "Нет свежих сделок · соединение активно"
                        t==null -> "Прогрев окна сделок 30 секунд"
                        else -> "Потоки не согласованы"
                    }
                    mutable.value=FeedStatus(message,symbol,latest?.takeIf { tradeFresh }?.price,flow,bars.size,analysis.state.phase,if(environment==AccountEnvironment.LIVE&&rules==null)"Нет торговых фильтров Binance · новые входы заблокированы" else analysis.reason,bars.values.toList().takeLast(60),tradeAge,depthAge,reconnects,lastError,SystemClock.elapsedRealtime(),environment,snapshot,marketAge)
                    lastUi=now
                }
            }
        } finally { depth.cancel(); market.cancel(); inbox.cancel(); tracker.gap(System.currentTimeMillis(),symbol) }
    }
}
