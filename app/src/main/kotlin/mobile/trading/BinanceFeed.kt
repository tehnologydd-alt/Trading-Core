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

data class FeedStatus(val message: String = "Остановлен", val symbol: String = "BTCUSDT", val price: Double? = null, val flow: Flow? = null, val bars: Int = 0, val phase: Phase? = null, val reason: String = "", val candles: List<Candle> = emptyList(), val tradeAge:Long?=null, val depthAge:Long?=null, val reconnects:Int=0, val lastError:String?=null, val sampledElapsedMs:Long?=null,val environment:AccountEnvironment=AccountEnvironment.LIVE,val executionBook:BookSnapshot?=null,val marketEventAge:Long?=null,val recoveryStatus:String?=null,val displayRules:VirtualSymbolRules?=null,val lastErrorAt:Long?=null,val retryDelayMs:Long?=null)
/** Public USD-M data; no keys, no order submission. */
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
    private fun closedCandles(symbol:String,cutoff:Long,interval:String="1m"):List<Candle>{
        require(interval in setOf("1m","5m","15m","1h"))
        val rows=JSONArray(rest("/fapi/v1/klines?symbol=$symbol&interval=$interval&limit=121"))
        return (0 until rows.length()).mapNotNull{i->
            val k=rows.getJSONArray(i);val end=k.getLong(6)
            if(end<cutoff)Candle(end,k.getDouble(1),k.getDouble(2),k.getDouble(3),k.getDouble(4))else null
        }
    }
    private fun latestTrade(symbol:String):MarketTrade?{
        val rows=JSONArray(rest("/fapi/v1/aggTrades?symbol=$symbol&limit=1"))
        if(rows.length()!=1)return null
        val e=rows.getJSONObject(0)
        return MarketTrade(e.getLong("a"),e.getLong("T"),e.getDouble("p"),e.getDouble("q"),e.getBoolean("m"))
    }
    private fun levels(a: JSONArray)=List(a.length()) { i -> a.getJSONArray(i).let { Level(it.getDouble(0),it.getDouble(1)) } }
    suspend fun run(symbol: String) = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT")))
        var delayMs=1000L; var reconnects=0; var lastError:String?=null; var lastErrorAt:Long?=null
        try { while(isActive) {
            mutable.value=mutable.value.copy(message="Подключение",symbol=symbol,price=null,flow=null,tradeAge=null,depthAge=null,reconnects=reconnects,lastError=lastError,sampledElapsedMs=null,executionBook=null,marketEventAge=null,recoveryStatus=null,lastErrorAt=lastErrorAt,retryDelayMs=null)
            var healthySince:Long?=null
            suspend fun retry(reason:String){
                val elapsed=SystemClock.elapsedRealtime()
                val base=FeedReconnect.baseDelay(delayMs,healthySince?.let{elapsed-it}?:0L)
                val wait=FeedReconnect.withJitter(base,kotlin.random.Random.nextLong(0L,1001L))
                delayMs=FeedReconnect.nextDelay(base)
                reconnects++; lastError=reason.take(220); lastErrorAt=System.currentTimeMillis()
                mutable.value=mutable.value.copy(message="Переподключение",price=null,flow=null,tradeAge=null,depthAge=null,reconnects=reconnects,lastError=lastError,sampledElapsedMs=null,executionBook=null,marketEventAge=null,recoveryStatus=null,lastErrorAt=lastErrorAt,retryDelayMs=wait)
                delay(wait)
            }
            try {
                tracker.gap(System.currentTimeMillis(),symbol)
                session(symbol,reconnects,lastError,lastErrorAt){healthy->
                    if(healthy){if(healthySince==null)healthySince=SystemClock.elapsedRealtime()}else healthySince=null
                }
                delayMs=1000
            }
            catch(e: TimeoutCancellationException) { retry("TIMEOUT") }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { retry(e.message?:e.javaClass.simpleName) }
        } } finally { mutable.value=FeedStatus(symbol=symbol,environment=environment); tracker.gap(System.currentTimeMillis(),symbol) }
    }
    private suspend fun session(symbol: String,reconnects:Int,lastError:String?,lastErrorAt:Long?,onHealth:(Boolean)->Unit):Unit = coroutineScope {
        val before=SystemClock.elapsedRealtime()
        val server=JSONObject(rest("/fapi/v1/time")).getLong("serverTime")
        val clock=ExchangeClock.sample(server,before,SystemClock.elapsedRealtime())
        fun now()=clock.now(SystemClock.elapsedRealtime())
        // Refresh public symbol filters at each session start. No new virtual order without them.
        val rules=if(environment==AccountEnvironment.LIVE)try{symbolRules(symbol)}catch(_:Exception){null}else null
        val inbox=Channel<String>(4096)
        val lower=symbol.lowercase(java.util.Locale.ROOT)
        // A closed channel can still contain buffered messages. Never consume those as live
        // market evidence after a known socket failure.
        val failure=java.util.concurrent.atomic.AtomicReference<Exception?>(null)
        fun fail(source:String,reason:String,cause:Throwable?=null){
            val error=IllegalStateException("$source · $reason",cause)
            if(failure.compareAndSet(null,error)){
                inbox.close(error)
            }
        }
        fun checkFailure(){failure.get()?.let{throw it}}
        fun connect(url: String,source:String)=client.newWebSocket(Request.Builder().url(url).build(),object: WebSocketListener() {
            override fun onMessage(ws: WebSocket,text: String) {
                if(failure.get()!=null)return
                if(inbox.trySend(text).isFailure) { fail(source,"STREAM_OVERFLOW"); ws.cancel() }
            }
            override fun onFailure(ws: WebSocket,t: Throwable,response: Response?) {
                fail(source,FeedReconnect.describe(t.message?:t.javaClass.simpleName)+(response?.let{" · HTTP "+it.code}?:""),t)
            }
            override fun onClosed(ws: WebSocket,code: Int,reason: String) { fail(source,"WS $code "+reason.take(80)) }
            override fun onClosing(ws: WebSocket,code: Int,reason: String) { fail(source,"WS $code "+reason.take(80)); ws.close(code,null) }
        })
        val legacy=environment==AccountEnvironment.DEMO&&reconnects%2==1
        val depthRoute=if(legacy)"/ws/" else "/public/ws/"
        val marketRoute=if(legacy)"/stream" else "/market/stream"
        val depth=connect(environment.wsHost+depthRoute+lower+"@depth20@100ms","Стакан WS")
        val market=connect(environment.wsHost+marketRoute+"?streams="+lower+"@aggTrade/"+lower+"@kline_1m","Рынок WS")
        try {
            val book=TopBook(); val trades=TradeWindow(); val bars=sortedMapOf<Long,Candle>(); val core=MarketCore()
            val loadedAt=now()
            MarketRecovery.mergeClosed(bars,closedCandles(symbol,loadedAt),loadedAt)
            var lastMarketEvent=0L
            var pendingTrade:MarketTrade?=null
            val depthContinuity=DepthContinuity()
            fun depthGap(at:Long){if(environment==AccountEnvironment.LIVE)tracker.bookGap(symbol,at)}
            fun consume(e: JSONObject) {
                check(e.getString("s")==symbol)
                val type=e.getString("e")
                if(type=="aggTrade"||type=="kline") {
                    val event=e.getLong("E")
                    if(now()-event in -3000L..60_000L) lastMarketEvent=maxOf(lastMarketEvent,event)
                }
                when(type) {
                    "depthUpdate" -> {
                        val incoming=BookSnapshot(e.getLong("u"),e.getLong("E"),levels(e.getJSONArray("b")),levels(e.getJSONArray("a")))
                        // Execution consumes every accepted fresh depth event, not the UI's 500ms sample.
                        // Repeated or older update IDs cannot consume liquidity twice.
                        if(book.update(incoming)&&environment==AccountEnvironment.LIVE){
                            val observedAt=now()
                            if(depthContinuity.observe(incoming,observedAt,::depthGap)){
                                tracker.onBook(symbol,incoming,observedAt,rules,if(pendingTrade==null)trades.latest() else null)
                            }
                        }
                    }
                    "aggTrade" -> {
                        val tick=MarketTrade(e.getLong("a"),e.getLong("T"),e.getDouble("p"),e.getDouble("q"),e.getBoolean("m"))
                        val previous=trades.latest()
                        if(previous!=null && tick.id>previous.id+1) error("TRADE_SEQUENCE_GAP")
                        trades.add(tick)
                        if((previous==null || tick.id>previous.id) && now()-tick.time in 0..5000) tracker.onTrade(symbol,tick,if(environment==AccountEnvironment.LIVE&&(rules==null||depthContinuity.interrupted||depthContinuity.lastFreshTime!=book.time))null else book.snapshot(now()),now(),rules)
                    }
                    "kline" -> { val k=e.getJSONObject("k"); if(k.getBoolean("x")) { val t=k.getLong("T"); bars[t]=Candle(t,k.getDouble("o"),k.getDouble("h"),k.getDouble("l"),k.getDouble("c")); while(bars.size>120) bars.remove(bars.firstKey()) } }
                }
            }
            val qualityFlow=ArrayDeque<Flow>()
            var higher=emptyMap<Long,List<Candle>>()
            var higherJob:Deferred<Map<Long,List<Candle>>>?=null
            var nextHigher=0L
            var lastUi=0L
            var lastQualityRefresh=0L
            var recovered=false
            val initializedAt=now()
            var tradeProbe:Deferred<MarketTrade?>?=null
            var candleProbe:Deferred<List<Candle>?>?=null
            var candleCutoff=0L
            var nextTradeProbe=initializedAt+10_000L
            var nextCandleProbe=initializedAt+2000L
            var pendingUntil=0L
            var tradeDiagnostic:String?=null
            var candleDiagnostic:String?=null
            while(isActive) {
                checkFailure()
                val raw=withTimeoutOrNull(500) { JSONObject(inbox.receive()) }
                checkFailure()
                if(raw!=null) consume(raw.optJSONObject("data")?:raw)
                checkFailure()
                val now=now()
                if(now-lastUi>=500) {
                    val depthAge=book.time.takeIf{it>0}?.let{now-it}
                    val marketAge=lastMarketEvent.takeIf{it>0}?.let{now-it}
                    FeedWatchdog.reconnectReason(now-initializedAt,depthAge,marketAge)?.let{error(it)}
                    onHealth(depthAge!=null&&depthAge in 0L..1000L&&FeedWatchdog.marketFresh(marketAge))
                    if(environment==AccountEnvironment.LIVE)depthContinuity.check(now,::depthGap)
                    val snapshot=book.snapshot(now)?.takeUnless{environment==AccountEnvironment.LIVE&&(depthContinuity.interrupted||depthContinuity.lastFreshTime!=it.time)}
                    if(environment==AccountEnvironment.LIVE)tracker.onEntryClock(symbol,now)
                    val b=book.totals(now); val t=trades.totals(now); val latest=trades.latest()
                    val tradeAge=latest?.let{now-it.time}
                    val tradeFresh=FeedWatchdog.tradeFresh(tradeAge)
                    val finishedTrade=tradeProbe
                    if(finishedTrade!=null&&finishedTrade.isCompleted){
                        val observed=finishedTrade.await();tradeProbe=null
                        if(observed==null){
                            tradeDiagnostic="REST сделок недоступен";nextTradeProbe=now+120_000L
                        }else when(MarketRecovery.compareTrade(latest,observed,loadedAt,now)){
                            TradeProbeResult.AHEAD->{pendingTrade=observed;pendingUntil=now+3000L;tradeDiagnostic="REST впереди WS · сверка"}
                            TradeProbeResult.CAUGHT_UP->tradeDiagnostic="REST и WS согласованы"
                            TradeProbeResult.UNKNOWN->tradeDiagnostic="REST: недостаточно данных для сверки"
                        }
                    }
                    pendingTrade?.let{observed->
                        if(latest!=null&&latest.id>=observed.id){pendingTrade=null;tradeDiagnostic="WS догнал REST"}
                        else if(now>=pendingUntil)error("TRADE_WS_MISSING")
                    }
                    if(tradeProbe==null&&pendingTrade==null&&now>=nextTradeProbe&&(tradeAge==null||tradeAge>10_000L)){
                        nextTradeProbe=now+60_000L
                        tradeDiagnostic="Сверка сделок REST"
                        tradeProbe=async(Dispatchers.IO){
                            try{latestTrade(symbol)}catch(e:CancellationException){throw e}catch(_:Exception){null}
                        }
                    }
                    val finishedCandles=candleProbe
                    if(finishedCandles!=null&&finishedCandles.isCompleted){
                        val rows=finishedCandles.await();candleProbe=null
                        if(rows==null){candleDiagnostic="REST свечей недоступен";nextCandleProbe=now+120_000L}
                        else{
                            val added=MarketRecovery.mergeClosed(bars,rows,candleCutoff)
                            candleDiagnostic=if(added>0)"REST восстановлено свечей: $added" else "REST свечи сверены"
                        }
                    }
                    val candleGap=MarketRecovery.candleGap(bars.values.toList(),now)
                    if(candleProbe==null&&candleGap&&now>=nextCandleProbe){
                        nextCandleProbe=now+15_000L;candleCutoff=now
                        val cutoff=candleCutoff
                        candleDiagnostic="Восстановление свечей REST"
                        candleProbe=async(Dispatchers.IO){
                            try{closedCandles(symbol,cutoff)}catch(e:CancellationException){throw e}catch(_:Exception){null}
                        }
                    }
                    val qualityFlowNow=if(pendingTrade==null&&b!=null && t!=null && latest!=null && tradeFresh && kotlin.math.abs(book.time-latest.time)<=2000) OrderFlow.calculate(minOf(book.time,latest.time),b.first,b.second,t.first,t.second) else null
                    // Candle recovery must not discard independently synchronized depth/trade evidence.
                    val flow=qualityFlowNow.takeUnless{candleGap}
                    if(!recovered && flow!=null && latest!=null && now-latest.time in 0..2000) { recovered=tracker.recoverPaper(symbol,latest) }
                    if(environment==AccountEnvironment.LIVE){
                        val job=higherJob
                        if(job!=null&&job.isCompleted){
                            val received=job.await()
                            higher=higher+received.filterValues{it.size>=30}
                            higherJob=null
                            if(received.size<3||received.values.any{it.size<30})nextHigher=minOf(nextHigher,now+15_000L)
                        }
                        if(higherJob==null&&now>=nextHigher){
                            nextHigher=now+60_000L
                            val cutoff=now
                            higherJob=async(Dispatchers.IO){
                                buildMap{for((tf,interval) in listOf(300_000L to "5m",900_000L to "15m",3_600_000L to "1h")){
                                    try{put(tf,closedCandles(symbol,cutoff,interval))}catch(e:CancellationException){throw e}catch(_:Exception){}
                                }}
                            }
                        }
                        if(qualityFlowNow!=null&&qualityFlow.lastOrNull()?.time?.let{qualityFlowNow.time>it}!=false)qualityFlow.addLast(qualityFlowNow)
                        while(qualityFlow.firstOrNull()?.let{now-it.time>300_000L}==true)qualityFlow.removeFirst()
                    }
                    val analysis=core.analyze(symbol,60_000,bars.values.toList(),flow,now)
                    if(environment==AccountEnvironment.LIVE&&now-lastQualityRefresh>=10_000L){
                        tracker.refreshQuality(symbol,now){c->
                            // Reuse the signal candle's state, not the most recent candle's impulse.
                            val anchored=bars.values.filter{it.closeTime<=c.time}
                            val state=core.analyze(symbol,c.key.timeframeMs,anchored,null,c.time).state
                            ForecastQuality.measure(c,state,anchored,qualityFlowNow,qualityFlow.toList(),higher,snapshot,now)
                        }
                        lastQualityRefresh=now
                    }
                    // Analytical publication is independent of wallet, leverage and execution risk.
                    // Each execution mode validates its own actual plan before opening.
                    analysis.candidates.forEach { c ->
                        if(environment==AccountEnvironment.LIVE){rules?.normalize(c)?.let{normalized->
                            val q=ForecastQuality.measure(normalized,analysis.state,bars.values.toList(),flow,qualityFlow.toList(),higher,snapshot,now)
                            val base=normalized.copy(id=BookExecution.PREFIX+c.id)
                            val proposed=StructuralTargets.propose(base,bars.values.toList(),higher,now)?.let{rules?.normalize(it)}
                                ?.takeIf{StructuralTargets.valid(base,it)}
                            val stop=StructuralStop.propose(base,bars.values.toList(),higher)?.let{rules?.normalize(it)}?.takeIf{StructuralStop.valid(base,it)}
                            tracker.publish(base,now,q,proposed,stop)
                        }}
                        else tracker.publish(c.copy(id=environment.forecastId(c.id)),now)
                    }
                    val message=when {
                        pendingTrade!=null -> "Сверка пропущенных сделок"
                        candleGap -> "Ожидание восстановления свечей"
                        flow!=null -> "Синхронизирован"
                        b==null -> "Стакан не готов или устарел"
                        !FeedWatchdog.marketFresh(marketAge) -> "Ожидание рыночного потока"
                        !tradeFresh -> "Нет свежих сделок · соединение активно"
                        t==null -> "Прогрев окна сделок 30 секунд"
                        else -> "Потоки не согласованы"
                    }
                    checkFailure()
                    mutable.value=FeedStatus(message,symbol,latest?.takeIf { tradeFresh }?.price,flow,bars.size,analysis.state.phase,if(environment==AccountEnvironment.LIVE&&rules==null)"Нет торговых фильтров Binance · новые входы заблокированы" else analysis.reason,bars.values.toList().takeLast(60),tradeAge,depthAge,reconnects,lastError,SystemClock.elapsedRealtime(),environment,snapshot,marketAge,listOfNotNull(tradeDiagnostic,candleDiagnostic,if(environment==AccountEnvironment.LIVE)"Стакан: разрывов "+depthContinuity.interruptions+" · макс. возраст "+depthContinuity.maxDelayMs+" мс"+(if(depthContinuity.interrupted)" · исполнение приостановлено" else "")else null).joinToString(" · ").ifEmpty{null},rules,lastErrorAt)
                    lastUi=now
                }
            }
        } finally {
            mutable.value=mutable.value.copy(message="Поток остановлен · синхронизация",price=null,flow=null,tradeAge=null,depthAge=null,sampledElapsedMs=null,executionBook=null,marketEventAge=null,recoveryStatus=null)
            depth.cancel(); market.cancel(); inbox.cancel(); tracker.gap(System.currentTimeMillis(),symbol)
        }
    }
}
