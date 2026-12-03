package core
fun main() {
    val b=LocalBook(); val bids=(1..20).map { Level(it.toDouble(),1.0) }; val asks=(21..40).map { Level(it.toDouble(),1.0) }
    b.snapshot(100,bids,asks); check(b.totals(1000)==null)
    b.update(DepthDelta(95,99,94,1000,emptyList(),emptyList())); check(b.totals(1000)==null)
    b.update(DepthDelta(99,101,98,1000,listOf(Level(20.0,2.0)),emptyList())); check(b.totals(1000)==(230.0 to 610.0))
    b.update(DepthDelta(102,102,101,1100,listOf(Level(20.0,0.0),Level(0.5,1.0)),emptyList())); check(b.totals(1100)==(190.5 to 610.0)); check(b.totals(7000)==null)
    check(runCatching { b.update(DepthDelta(104,104,103,1200,emptyList(),emptyList())) }.isFailure); check(b.totals(1200)==null)
    val t=TradeWindow(); t.add(MarketTrade(1,1000,100.0,2.0,false)); check(t.totals(1000)==null)
    t.add(MarketTrade(2,31000,100.0,1.0,true)); check(t.totals(31000)==(200.0 to 100.0)); check(t.totals(37000)==null)
    check(runCatching { t.add(MarketTrade(4,32000,100.0,1.0,false)) }.isFailure)
    println("PASS live market: snapshot, bridge, delta, deletion, gap, stale data, trade window, aggressor, sequence")
}
