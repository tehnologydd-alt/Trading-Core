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

data class FeedStatus(val message: String = "Остановлен", val symbol: String = "BTCUSDT", val price: Double? = null, val flow: Flow? = null, val bars: Int = 0, val phase: Phase? = null, val reason: String = "", val candles: List<Candle> = emptyList())
/** Foreground-only public USD-M data; no keys, no order submission. */
class BinanceFeed(private val tracker: ForecastTracker) {
    private val client=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS).pingInterval(20,TimeUnit.SECONDS).build()
    private val mutable=MutableStateFlow(FeedStatus()); val status=mutable.asStateFlow()
    private fun rest(path: String): String = client.newCall(Request.Builder().url("https://fapi.binance.com$path").build()).execute().use { r -> check(r.isSuccessful) { "HTTP ${r.code}" }; checkNotNull(r.body).string() }
    private fun levels(a: JSONArray)=List(a.length()) { i -> a.getJSONArray(i).let { Level(it.getDouble(0),it.getDouble(1)) } }
    suspend fun run(symbol: String) = withContext(Dispatchers.IO) {
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT")))
        var delayMs=1000L
        try { while(isActive) {
            mutable.value=FeedStatus("Подключение",symbol)
            try { tracker.gap(System.currentTimeMillis(),symbol); session(symbol); delayMs=1000 }
            catch(e: TimeoutCancellationException) { mutable.value=FeedStatus("Тайм-аут потока",symbol); delay(delayMs); delayMs=(delayMs*2).coerceAtMost(30_000) }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { mutable.value=FeedStatus("Переподключение: ${e.message?.take(100) ?: e.javaClass.simpleName}",symbol); delay(delayMs); delayMs=(delayMs*2).coerceAtMost(30_000) }
        } } finally { mutable.value=FeedStatus(symbol=symbol); tracker.gap(System.currentTimeMillis(),symbol) }
    }
    private suspend fun session(symbol: String) = coroutineScope {
        val inbox=Channel<String>(4096)
        val lower=symbol.lowercase(java.util.Locale.ROOT)
        fun connect(url: String)=client.newWebSocket(Request.Builder().url(url).build(),object: WebSocketListener() {
            override fun onMessage(ws: WebSocket,text: String) { if(inbox.trySend(text).isFailure) { inbox.close(IllegalStateException("STREAM_OVERFLOW")); ws.cancel() } }
            override fun onFailure(ws: WebSocket,t: Throwable,response: Response?) { inbox.close(t) }
            override fun onClosed(ws: WebSocket,code: Int,reason: String) { inbox.close(IllegalStateException("WS $code")) }
            override fun onClosing(ws: WebSocket,code: Int,reason: String) { inbox.close(IllegalStateException("WS $code")); ws.close(code,null) }
        })
        val depth=connect("wss://fstream.binance.com/public/ws/$lower@depth@100ms")
        val market=connect("wss://fstream.binance.com/market/stream?streams=$lower@aggTrade/$lower@kline_1m")
        try {
            // Wait for the first depth event before taking the REST snapshot, preserving its sequence.
            val initial=mutableListOf<JSONObject>()
            withTimeout(15_000) { do { val raw=JSONObject(inbox.receive()); val event=raw.optJSONObject("data")?:raw; initial.add(event); check(initial.size<=4096) } while(event.optString("e")!="depthUpdate") }
            val snapshot=JSONObject(rest("/fapi/v1/depth?symbol=$symbol&limit=1000"))
            val book=LocalBook(); book.snapshot(snapshot.getLong("lastUpdateId"),levels(snapshot.getJSONArray("bids")),levels(snapshot.getJSONArray("asks")))
            val trades=TradeWindow(); val bars=sortedMapOf<Long,Candle>(); val core=MarketCore()
            val loadedAt=System.currentTimeMillis()
            val history=JSONArray(rest("/fapi/v1/klines?symbol=$symbol&interval=1m&limit=121"))
            for(i in 0 until history.length()) { val k=history.getJSONArray(i); val end=k.getLong(6); if(end<loadedAt) bars[end]=Candle(end,k.getDouble(1),k.getDouble(2),k.getDouble(3),k.getDouble(4)) }
            fun consume(e: JSONObject) {
                check(e.getString("s")==symbol)
                when(e.getString("e")) {
                    "depthUpdate" -> book.update(DepthDelta(e.getLong("U"),e.getLong("u"),e.getLong("pu"),e.getLong("E"),levels(e.getJSONArray("b")),levels(e.getJSONArray("a"))))
                    "aggTrade" -> {
                        val tick=MarketTrade(e.getLong("a"),e.getLong("T"),e.getDouble("p"),e.getDouble("q"),e.getBoolean("m"))
                        val previous=trades.latest()
                        if(previous!=null && tick.id>previous.id+1) error("TRADE_SEQUENCE_GAP")
                        trades.add(tick)
                        if(previous==null || tick.id>previous.id) tracker.onTrade(symbol,tick)
                    }
                    "kline" -> { val k=e.getJSONObject("k"); if(k.getBoolean("x")) { val t=k.getLong("T"); bars[t]=Candle(t,k.getDouble("o"),k.getDouble("h"),k.getDouble("l"),k.getDouble("c")); while(bars.size>120) bars.remove(bars.firstKey()) } }
                }
            }
            initial.forEach(::consume)
            var lastUi=0L
            var recovered=false
            val initializedAt=System.currentTimeMillis()
            while(isActive) {
                val raw=withTimeout(15_000) { JSONObject(inbox.receive()) }; consume(raw.optJSONObject("data")?:raw)
                val now=System.currentTimeMillis()
                if(now-lastUi>=500) {
                    if(now-initializedAt>45_000) { check(now-book.time in 0..15_000) { "STALE_DEPTH" }; check(trades.latest()?.let { now-it.time in 0..15_000 } == true) { "STALE_TRADES" } }
                    val b=book.totals(now); val t=trades.totals(now); val latest=trades.latest()
                    val flow=if(b!=null && t!=null && latest!=null && kotlin.math.abs(book.time-latest.time)<=2000) OrderFlow.calculate(minOf(book.time,latest.time),b.first,b.second,t.first,t.second) else null
                    if(!recovered && flow!=null && latest!=null && now-latest.time in 0..2000) { recovered=tracker.recoverPaper(symbol,latest) }
                    val analysis=core.analyze(symbol,60_000,bars.values.toList(),flow,now)
                    analysis.candidates.forEach { tracker.publish(it,now) }
                    mutable.value=FeedStatus(if(flow!=null) "Синхронизирован" else "Ожидание актуальных данных",symbol,latest?.takeIf { now-it.time in 0..5000 }?.price,flow,bars.size,analysis.state.phase,analysis.reason,bars.values.toList().takeLast(60))
                    lastUi=now
                }
            }
        } finally { depth.cancel(); market.cancel(); inbox.cancel(); tracker.gap(System.currentTimeMillis(),symbol) }
    }
}
