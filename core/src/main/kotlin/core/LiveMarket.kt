package core

import java.util.TreeMap

data class Level(val price: Double, val quantity: Double) {
    init { require(price.isFinite() && price > 0 && quantity.isFinite() && quantity >= 0) }
}
data class DepthDelta(val first: Long, val last: Long, val previous: Long, val time: Long, val bids: List<Level>, val asks: List<Level>) {
    init { require(first > 0 && last >= first && time > 0) }
}
/** Single-consumer book: buffer WS before REST; never use an unbridged or gapped snapshot. */
class LocalBook {
    private val bids = TreeMap<Double, Double>(reverseOrder())
    private val asks = TreeMap<Double, Double>()
    private var last = 0L
    private var bridged = false
    var time = 0L; private set
    private fun apply(map: MutableMap<Double, Double>, levels: List<Level>) { levels.forEach { if (it.quantity == 0.0) map.remove(it.price) else map[it.price] = it.quantity } }
    fun snapshot(id: Long, b: List<Level>, a: List<Level>) { require(id > 0); bids.clear(); asks.clear(); apply(bids,b); apply(asks,a); last=id; bridged=false; time=0 }
    fun update(d: DepthDelta) {
        require(last > 0)
        if (d.last < last || (bridged && d.last == last)) return
        if (!(if (bridged) d.previous == last else d.first <= last && d.last >= last)) { bridged=false; time=0; error("DEPTH_SEQUENCE_GAP") }
        apply(bids,d.bids); apply(asks,d.asks); last=d.last; time=d.time; bridged=true
        if (bids.isEmpty() || asks.isEmpty() || bids.firstKey() >= asks.firstKey()) { bridged=false; time=0; error("INVALID_BOOK") }
    }
    fun totals(now: Long, depth: Int = 20): Pair<Double,Double>? {
        require(depth > 0)
        if (!bridged || now-time !in 0..5000 || bids.size < depth || asks.size < depth) return null
        return bids.entries.take(depth).sumOf { it.key*it.value } to asks.entries.take(depth).sumOf { it.key*it.value }
    }
}
data class MarketTrade(val id: Long, val time: Long, val price: Double, val quantity: Double, val buyerMaker: Boolean) {
    init { require(id >= 0 && time > 0 && price.isFinite() && price > 0 && quantity.isFinite() && quantity > 0) }
}
class TradeWindow(private val duration: Long = 30_000) {
    private val trades = java.util.ArrayDeque<MarketTrade>(); private var lastId = -1L; private var started = 0L
    fun add(t: MarketTrade) {
        if(t.id <= lastId) return
        if(lastId >= 0 && (t.id != lastId+1 || t.time < trades.last().time)) error("TRADE_SEQUENCE_GAP")
        if(started == 0L) started=t.time
        lastId=t.id; trades.addLast(t)
        while(trades.size > 1 && t.time-trades.first().time > duration) trades.removeFirst()
        require(trades.size <= 50_000) { "TRADE_WINDOW_OVERFLOW" }
    }
    fun totals(now: Long): Pair<Double,Double>? {
        val last=trades.lastOrNull() ?: return null
        if(now-last.time !in 0..5000 || now-started < duration) return null
        var buy=0.0; var sell=0.0
        for(t in trades) if(now-t.time in 0..duration) { if(t.buyerMaker) sell+=t.price*t.quantity else buy+=t.price*t.quantity }
        return buy to sell
    }
    fun latest()=trades.lastOrNull()
}
