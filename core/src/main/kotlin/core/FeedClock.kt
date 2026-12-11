package core
/** Binance server time anchored to a monotonic device clock. */
data class ExchangeClock(val serverMs:Long,val midpointElapsed:Long,val roundTripMs:Long){
    init{require(serverMs>0&&midpointElapsed>=0&&roundTripMs in 0..3000)}
    fun now(elapsed:Long)=serverMs+(elapsed-midpointElapsed)
    companion object{fun sample(server:Long,before:Long,after:Long)=ExchangeClock(server,before+(after-before)/2,after-before)}
}
data class BookSnapshot(val id:Long,val time:Long,val bids:List<Level>,val asks:List<Level>)
/** Each partial-depth update is a complete top-N snapshot, not a diff. */
class TopBook(private val depth:Int=20){
    private var latest:BookSnapshot?=null
    val time get()=latest?.time?:0L
    fun update(s:BookSnapshot):Boolean{
        require(s.id>0&&s.time>0)
        if(latest?.let{s.id<=it.id}==true)return false
        require(s.bids.size==depth&&s.asks.size==depth){"DEPTH_INCOMPLETE"}
        require((s.bids+s.asks).all{it.quantity>0}&&s.bids.zipWithNext().all{(a,b)->a.price>b.price}&&s.asks.zipWithNext().all{(a,b)->a.price<b.price}&&s.bids.first().price<s.asks.first().price){"DEPTH_INVALID"}
        latest=s
        return true
    }
    fun snapshot(now:Long):BookSnapshot?=latest?.takeIf{BookExecution.fresh(it,now)}
    fun totals(now:Long):Pair<Double,Double>?{
        val s=latest?:return null
        if(now-s.time !in 0..5000)return null
        return s.bids.sumOf{it.price*it.quantity} to s.asks.sumOf{it.price*it.quantity}
    }
}

/** Track the last actually processed depth event, independently of the UI clock.
 * Top-N update IDs are not assumed to be consecutive. An observed stale/future
 * snapshot or a time discontinuity is enough to quarantine execution evidence.
 */
class DepthContinuity {
    var lastFreshTime:Long=0L; private set
    var interrupted:Boolean=false; private set
    var interruptions:Int=0; private set
    var maxDelayMs:Long=0L; private set
    private fun interrupt(onGap:(Long)->Unit){
        if(lastFreshTime>0&&!interrupted){
            interrupted=true
            interruptions++
            onGap(lastFreshTime)
        }
    }
    fun observe(book:BookSnapshot,now:Long,onGap:(Long)->Unit):Boolean{
        maxDelayMs=maxOf(maxDelayMs,(now-book.time).coerceAtLeast(0))
        if(!BookExecution.fresh(book,now)||book.time<lastFreshTime){
            interrupt(onGap)
            return false
        }
        if(lastFreshTime>0&&book.time-lastFreshTime>1000L)interrupt(onGap)
        lastFreshTime=book.time
        interrupted=false
        return true
    }
    fun check(now:Long,onGap:(Long)->Unit){
        if(lastFreshTime>0&&now-lastFreshTime>1000L)interrupt(onGap)
    }
}

/** Data freshness is independent of transport liveness. A quiet aggTrade stream alone is not a gap. */
object FeedWatchdog {
    fun tradeFresh(age:Long?):Boolean=age!=null&&age in 0L..5000L
    fun marketFresh(age:Long?):Boolean=age!=null&&age in -3000L..60_000L
    fun reconnectReason(sessionAge:Long,depthAge:Long?,marketEventAge:Long?):String? {
        if(sessionAge>45_000L&&(depthAge==null||depthAge !in 0L..15_000L))return "STALE_DEPTH"
        if(sessionAge>60_000L&&!marketFresh(marketEventAge))return "STALE_MARKET"
        return null
    }
}

/** REST is evidence for feed repair, never an executable price or a synthetic fill. */
enum class TradeProbeResult { CAUGHT_UP, AHEAD, UNKNOWN }
object MarketRecovery {
    fun compareTrade(ws:MarketTrade?,rest:MarketTrade,sessionStart:Long,now:Long):TradeProbeResult {
        if(rest.time>now+3000L)return TradeProbeResult.UNKNOWN
        if(ws==null)return if(rest.time>=sessionStart)TradeProbeResult.AHEAD else TradeProbeResult.UNKNOWN
        if(rest.id<ws.id)return TradeProbeResult.UNKNOWN
        if(rest.id==ws.id)return if(rest.time==ws.time&&rest.price==ws.price)TradeProbeResult.CAUGHT_UP else TradeProbeResult.UNKNOWN
        return if(rest.time>=ws.time)TradeProbeResult.AHEAD else TradeProbeResult.UNKNOWN
    }
    fun candleGap(bars:List<Candle>,now:Long):Boolean {
        val tail=bars.takeLast(60)
        if(tail.size<60||tail.zipWithNext().any{(a,b)->b.closeTime-a.closeTime!=60_000L})return true
        val expected=(now/60_000L)*60_000L-1L
        return now%60_000L>=2000L&&tail.last().closeTime<expected
    }
    fun mergeClosed(bars:java.util.SortedMap<Long,Candle>,incoming:List<Candle>,cutoff:Long):Int {
        var added=0
        for(c in incoming){
            if(c.closeTime<cutoff&&c.closeTime%60_000L==59_999L&&!bars.containsKey(c.closeTime)){bars[c.closeTime]=c;added++}
        }
        while(bars.size>120)bars.remove(bars.firstKey())
        return added
    }
}

/** Bounded retry backoff; reset only after sustained healthy public market data. */
object FeedReconnect {
    fun baseDelay(previous:Long,healthyFor:Long):Long=if(healthyFor>=60_000L)1000L else previous.coerceIn(1000L,30_000L)
    fun nextDelay(base:Long):Long=(base.coerceIn(1000L,30_000L)*2).coerceAtMost(30_000L)
    fun withJitter(base:Long,jitter:Long):Long=(base.coerceIn(1000L,30_000L)+jitter.coerceIn(0L,1000L)).coerceAtMost(30_000L)
    fun describe(raw:String):String {
        val lower=raw.lowercase(java.util.Locale.ROOT)
        val label=when{
            "software caused connection abort" in lower||"connection reset" in lower||"broken pipe" in lower->"Сетевое соединение прервано"
            "timed out" in lower||"timeout" in lower||"pong" in lower->"Тайм-аут соединения"
            "unable to resolve host" in lower||"unknown host" in lower->"Ошибка DNS"
            else->return raw
        }
        return "$label ($raw)"
    }
}
