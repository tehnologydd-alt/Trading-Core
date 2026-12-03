package core

fun main() {
    var passed=0
    fun test(name: String, f: ()->Unit) { f(); passed++; println("PASS $name") }
    val key=SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
    fun loss(i:Int)=Outcome("l$i",i.toLong(),-1.0,OutcomeMode.WORKING)
    fun win(i:Int)=Outcome("w$i",i.toLong(),1.0,OutcomeMode.SHADOW)
    test("watch, block, separate key, duplicate") {
        val b=FilterBook(); check(b.record(key,loss(1)).gate==Gate.ACTIVE); check(b.record(key,loss(2)).gate==Gate.WATCH); check(b.record(key,loss(2)).working.size==2); check(b.record(key,loss(3)).gate==Gate.BLOCKED); check(b.route(key)==OutcomeMode.SHADOW); check(b.route(key.copy(side=Side.SHORT))==OutcomeMode.WORKING)
    }
    test("four losses in five and positive sum exception") {
        val f=SignalFilter(FilterConfig(blockLosses=6)); var s=GateState(); listOf(-1.0,-1.0,1.0,-1.0,-1.0).forEachIndexed { i,v -> s=f.record(s,Outcome("a$i",i+1L,v,OutcomeMode.WORKING)) }; check(s.gate==Gate.BLOCKED)
        s=GateState(); listOf(-1.0,-1.0,8.0,-1.0,-1.0).forEachIndexed { i,v -> s=f.record(s,Outcome("b$i",i+1L,v,OutcomeMode.WORKING)) }; check(s.gate!=Gate.BLOCKED)
    }
    test("cooldown and shadow recovery") {
        val f=SignalFilter(FilterConfig(minBlockMs=10)); var s=GateState(); (1..3).forEach { s=f.record(s,loss(it)) }; (4..6).forEach { s=f.record(s,win(it)) }; check(s.gate==Gate.BLOCKED); s=f.record(s,win(13)); check(s.gate==Gate.ACTIVE); check(s.working.isEmpty()); check(s.processedIds.size==7)
    }
    test("old live positions do not restore gate; manual reset") {
        val f=SignalFilter(FilterConfig(minBlockMs=0)); var s=GateState(); (1..3).forEach { s=f.record(s,loss(it)) }; (4..6).forEach { s=f.record(s,Outcome("p$it",it.toLong(),2.0,OutcomeMode.WORKING)) }; check(s.gate==Gate.BLOCKED); check(f.manualReset(s).gate==Gate.ACTIVE)
    }
    test("range breakout, flow direction, stale flow, candle gap") {
        val bars=(1..60).map { i -> val c=if(i%2==0) 100.2 else 99.8; Candle(i*60_000L,c,100.8,99.2,c) }.toMutableList()
        bars[59]=Candle(60*60_000L,99.6,101.4,99.5,101.2)
        val now=bars.last().closeTime; val core=MarketCore(); val flow=Flow(now,0.3,0.4)
        val a=core.analyze("BTCUSDT",60_000,bars,flow,now); check(a.state.phase==Phase.RANGE); val c=a.candidates.single(); check(c.key.setup==Setup.BREAKOUT && c.key.side==Side.LONG); check(c.invalidation<c.referencePrice && c.targets.all { it>c.referencePrice }); check(core.analyze("BTCUSDT",60_000,bars,flow.copy(imbalance=-0.3),now).candidates.isEmpty()); check(core.analyze("BTCUSDT",60_000,bars,flow.copy(time=now-1),now).reason=="STALE_OR_MISSING_FLOW"); check(core.analyze("BTCUSDT",60_000,bars.toMutableList().also { it[40]=it[40].copy(closeTime=it[40].closeTime+1) },flow,now).reason=="STALE_OR_GAPPED_CANDLES")
    }
    test("insufficient data and flat flow") { check(MarketCore().analyze("BTCUSDT",60_000,emptyList(),null,1).reason=="INSUFFICIENT_HISTORY"); check(!Flow(1,0.0,0.2).confirms(Side.LONG)) }
    test("normalized book and executed trades; empty flow rejected") { val f=checkNotNull(OrderFlow.calculate(1,3.0,1.0,1.0,3.0)); check(kotlin.math.abs(f.imbalance-0.5)<1e-12 && kotlin.math.abs(f.tradeDelta+0.5)<1e-12); check(OrderFlow.calculate(1,0.0,0.0,1.0,1.0)==null); check(!f.confirms(Side.LONG) && !f.confirms(Side.SHORT)) }
    println("$passed test groups passed")
}
