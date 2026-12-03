package core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class Candle(val closeTime: Long, val open: Double, val high: Double, val low: Double, val close: Double) {
    init { require(closeTime > 0 && listOf(open, high, low, close).all { it.isFinite() && it > 0 } && high >= max(open, close) && low <= min(open, close) && high >= low) }
}
enum class Side { LONG, SHORT }
enum class Phase { UP, DOWN, RANGE, TRANSITION, UNKNOWN }
enum class Setup { CONTINUATION, REVERSAL, BREAKOUT, RANGE_BOUNCE }
data class Config(val swing: Int = 2, val lookback: Int = 60, val rangeBars: Int = 12, val minRangePct: Double = 0.003, val maxRangePct: Double = 0.03, val buffer: Double = 0.1, val maxAgeMs: Long = 120_000) {
    init { require(swing in 1..10 && rangeBars in 4..100 && lookback >= max(4*swing+4, rangeBars+2) && minRangePct > 0 && maxRangePct > minRangePct && buffer > 0 && maxAgeMs > 0) }
}
data class Flow(val time: Long, val imbalance: Double, val tradeDelta: Double) {
    init { require(time > 0 && imbalance.isFinite() && tradeDelta.isFinite() && imbalance in -1.0..1.0 && tradeDelta in -1.0..1.0) }
    fun confirms(side: Side): Boolean = if (side == Side.LONG) imbalance > 0 && tradeDelta > 0 else imbalance < 0 && tradeDelta < 0
}
data class Swing(val index: Int, val price: Double, val high: Boolean)
data class MarketState(val phase: Phase, val velocity: Double, val acceleration: Double, val swings: List<Swing>, val rangeLow: Double?, val rangeHigh: Double?)
data class SignalKey(val asset: String, val timeframeMs: Long, val setup: Setup, val phase: Phase, val side: Side, val version: String = "1.0.0")
data class Candidate(val id: String, val key: SignalKey, val time: Long, val referencePrice: Double, val invalidation: Double, val targets: List<Double>)
data class Analysis(val state: MarketState, val candidates: List<Candidate>, val reason: String)

class MarketCore(private val cfg: Config = Config()) {
    private fun swings(bars: List<Candle>): List<Swing> = buildList {
        for (i in cfg.swing until bars.size-cfg.swing) {
            val neighbors = (i-cfg.swing..i+cfg.swing).filter { it != i }
            if (neighbors.all { bars[i].high > bars[it].high }) add(Swing(i,bars[i].high,true))
            if (neighbors.all { bars[i].low < bars[it].low }) add(Swing(i,bars[i].low,false))
        }
    }
    private fun structure(s: List<Swing>): Phase {
        val h = s.filter { it.high }.takeLast(2); val l = s.filter { !it.high }.takeLast(2)
        if (h.size < 2 || l.size < 2) return Phase.UNKNOWN
        return when { h[1].price > h[0].price && l[1].price > l[0].price -> Phase.UP
            h[1].price < h[0].price && l[1].price < l[0].price -> Phase.DOWN
            else -> Phase.TRANSITION }
    }
    /** Reconstruct only the geometric stop anchor for a known v1 forecast, without generating a signal. */
    fun stopAnchor(c:Candidate,closedBars:List<Candle>):Long? {
        if(c.key.version!="1.0.0")return null
        val b=closedBars.filter{it.closeTime<=c.time}.sortedBy{it.closeTime}.takeLast(cfg.lookback)
        if(b.size!=cfg.lookback||b.last().closeTime!=c.time||b.last().close!=c.referencePrice||b.zipWithNext().any{(a,z)->z.closeTime-a.closeTime!=c.key.timeframeMs})return null
        val prior=b.dropLast(1);val x=b.last();val r=prior.takeLast(cfg.rangeBars)
        val long=c.key.side==Side.LONG
        val pad=r.map{it.high-it.low}.average()*cfg.buffer
        val anchor=when(c.key.setup){
            Setup.CONTINUATION,Setup.REVERSAL->{
                val s=swings(prior).lastOrNull{it.high!=long}?:return null
                prior[s.index]
            }
            Setup.BREAKOUT->if(long)r.last{it.low==r.minOf{v->v.low}} else r.last{it.high==r.maxOf{v->v.high}}
            Setup.RANGE_BOUNCE->{
                val rr=r+x
                if(long)rr.last{it.low==rr.minOf{v->v.low}} else rr.last{it.high==rr.maxOf{v->v.high}}
            }
        }
        val reconstructed=if(long)anchor.low-pad else anchor.high+pad
        return anchor.closeTime.takeIf{abs(reconstructed-c.invalidation)<=max(1e-9,abs(c.invalidation)*1e-10)}
    }
    fun analyze(asset: String, timeframeMs: Long, closedBars: List<Candle>, flow: Flow?, now: Long): Analysis {
        require(asset.isNotBlank() && timeframeMs > 0 && now > 0)
        val empty = MarketState(Phase.UNKNOWN,0.0,0.0,emptyList(),null,null)
        if (closedBars.size < cfg.lookback) return Analysis(empty,emptyList(),"INSUFFICIENT_HISTORY")
        val b = closedBars.takeLast(cfg.lookback)
        if (b.zipWithNext().any { (a,z) -> z.closeTime-a.closeTime != timeframeMs } || b.last().closeTime > now || now-b.last().closeTime >= timeframeMs) return Analysis(empty,emptyList(),"STALE_OR_GAPPED_CANDLES")
        val prior = b.dropLast(1); val x=b.last(); val p=prior.last(); val q=prior[prior.lastIndex-1]
        val s=swings(prior); val structural=structure(s)
        val r=prior.takeLast(cfg.rangeBars); val lo=r.minOf { it.low }; val hi=r.maxOf { it.high }; val width=hi-lo
        val range=width/p.close in cfg.minRangePct..cfg.maxRangePct && abs(r.last().close-r.first().close) <= width*0.35
        val phase=if (range && structural != Phase.UP && structural != Phase.DOWN) Phase.RANGE else structural
        val velocity=(x.close-p.close)/p.close; val acceleration=velocity-(p.close-q.close)/q.close
        val state=MarketState(phase,velocity,acceleration,s,lo,hi)
        if (flow == null || flow.time > now || flow.time < x.closeTime || now-flow.time > cfg.maxAgeMs) return Analysis(state,emptyList(),"STALE_OR_MISSING_FLOW")
        val h=s.lastOrNull { it.high }; val l=s.lastOrNull { !it.high }
        val pad=prior.takeLast(cfg.rangeBars).map { it.high-it.low }.average()*cfg.buffer
        val out=mutableListOf<Candidate>()
        fun add(setup: Setup, side: Side, invalid: Double) {
            if (!flow.confirms(side) || invalid <= 0 || !invalid.isFinite()) return
            val risk=if(side==Side.LONG) x.close-invalid else invalid-x.close
            if (risk<=0 || !risk.isFinite()) return
            val targets=(1..3).map { x.close+(if(side==Side.LONG) 1 else -1)*risk*it }
            if(targets.any { !it.isFinite() || it<=0 }) return
            val key=SignalKey(asset,timeframeMs,setup,phase,side)
            out.add(Candidate("$asset:$timeframeMs:${setup.name}:${side.name}:${x.closeTime}",key,x.closeTime,x.close,invalid,targets))
        }
        fun up(level: Double)=p.close<=level && x.close>level && velocity>0
        fun down(level: Double)=p.close>=level && x.close<level && velocity<0
        if (h!=null && l!=null) {
            if (phase==Phase.UP && l.index>h.index && up(h.price)) add(Setup.CONTINUATION,Side.LONG,l.price-pad)
            if (phase==Phase.DOWN && h.index>l.index && down(l.price)) add(Setup.CONTINUATION,Side.SHORT,h.price+pad)
            if (phase==Phase.DOWN && up(h.price)) add(Setup.REVERSAL,Side.LONG,l.price-pad)
            if (phase==Phase.UP && down(l.price)) add(Setup.REVERSAL,Side.SHORT,h.price+pad)
        }
        if (phase==Phase.RANGE) {
            if (up(hi)) add(Setup.BREAKOUT,Side.LONG,lo-pad)
            if (down(lo)) add(Setup.BREAKOUT,Side.SHORT,hi+pad)
            if (x.low<=lo && x.close>lo+width*0.15 && x.close<hi && velocity>0) add(Setup.RANGE_BOUNCE,Side.LONG,min(lo,x.low)-pad)
            if (x.high>=hi && x.close<hi-width*0.15 && x.close>lo && velocity<0) add(Setup.RANGE_BOUNCE,Side.SHORT,max(hi,x.high)+pad)
        }
        return Analysis(state,out,if(out.isEmpty()) "NO_CONFIRMED_SETUP" else "CANDIDATES")
    }
}
