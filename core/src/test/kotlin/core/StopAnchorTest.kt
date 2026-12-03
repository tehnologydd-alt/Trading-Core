package core
import kotlin.math.abs
fun main(){
    val bars=(0 until 60).map{i->Candle(60_000L*(i+1),100.0,102.0,98.0,100.0)}.toMutableList()
    bars[55]=Candle(60_000L*56,100.0,102.0,95.0,100.0)
    val pad=bars.dropLast(1).takeLast(12).map{it.high-it.low}.average()*0.1
    val c=Candidate("anchor",SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),bars.last().closeTime,100.0,95.0-pad,listOf(105.0,110.0,115.0))
    check(MarketCore().stopAnchor(c,bars)==bars[55].closeTime)
    check(MarketCore().stopAnchor(c.copy(invalidation=94.0),bars)==null)
    check(MarketCore().stopAnchor(c,bars.drop(1))==null)
    check(MarketCore().stopAnchor(c.copy(key=c.key.copy(version="2")),bars)==null)
    println("PASS: reconstruct verified stop anchor; reject missing history and mismatched stop")
}
