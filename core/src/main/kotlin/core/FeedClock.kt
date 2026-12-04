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
    fun update(s:BookSnapshot){
        require(s.id>0&&s.time>0)
        if(latest?.let{s.id<=it.id}==true)return
        require(s.bids.size==depth&&s.asks.size==depth){"DEPTH_INCOMPLETE"}
        require((s.bids+s.asks).all{it.quantity>0}&&s.bids.zipWithNext().all{(a,b)->a.price>b.price}&&s.asks.zipWithNext().all{(a,b)->a.price<b.price}&&s.bids.first().price<s.asks.first().price){"DEPTH_INVALID"}
        latest=s
    }
    fun snapshot(now:Long):BookSnapshot?=latest?.takeIf{BookExecution.fresh(it,now)}
    fun totals(now:Long):Pair<Double,Double>?{
        val s=latest?:return null
        if(now-s.time !in 0..5000)return null
        return s.bids.sumOf{it.price*it.quantity} to s.asks.sumOf{it.price*it.quantity}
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
