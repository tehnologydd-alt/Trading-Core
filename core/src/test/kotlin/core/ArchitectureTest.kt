package core
private class MemoryLedger : ForecastLedger, LedgerTransaction {
    private val forecasts = linkedMapOf<String, StoredForecast>()
    private val results = linkedMapOf<String, Pair<SignalKey,Outcome>>()
    override fun <T> transaction(block: LedgerTransaction.() -> T): T = synchronized(this) { block(this) }
    override fun forecast(id: String) = forecasts[id]
    override fun insertForecast(value: StoredForecast) { check(value.candidate.id !in forecasts); forecasts[value.candidate.id] = value }
    override fun outcome(id: String) = results[id]?.second
    override fun insertOutcome(key: SignalKey, value: Outcome) { check(value.id !in results); results[value.id] = key to value }
    override fun outcomes(key: SignalKey) = results.values.filter { it.first == key }.map { it.second }
    override fun summary() = LedgerSummary(forecasts.values.count { it.route == OutcomeMode.WORKING }, forecasts.values.count { it.route == OutcomeMode.SHADOW }, results.size)
}
fun main() {
    val ledger = MemoryLedger()
    var engine = ForecastCoordinator(ledger,SignalFilter(FilterConfig(minBlockMs=10)))
    val key = SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
    fun candidate(n: Int, k: SignalKey = key) = Candidate("${k.asset}-$n",k,n.toLong()*100,100.0,99.0,listOf(101.0,102.0,103.0))
    for (i in 1..3) { val c=candidate(i); check(engine.register(c).route == OutcomeMode.WORKING); engine.settle(c.id,c.time+1,-1.0) }
    check(engine.state(key).gate==Gate.BLOCKED)
    println("PASS: blocking and journal routing")
    engine = ForecastCoordinator(ledger,SignalFilter(FilterConfig(minBlockMs=10)))
    check(engine.state(key).gate==Gate.BLOCKED)
    val four=candidate(4); check(engine.register(four).route==OutcomeMode.SHADOW); check(engine.register(four).route==OutcomeMode.SHADOW)
    check(engine.summary()==LedgerSummary(3,1,3))
    println("PASS: reconstruction and forecast deduplication")
    check(engine.settle(four.id,401,1.0).gate==Gate.BLOCKED)
    engine.settle(four.id,401,1.0)
    check(runCatching { engine.settle(four.id,401,2.0) }.isFailure)
    check(engine.summary().completed==4)
    println("PASS: settlement deduplication and conflicting result rejection")
    val other=candidate(4,key.copy(asset="ETHUSDT")); check(engine.register(other).route==OutcomeMode.WORKING)
    println("PASS: independent signal key")
    for(i in 5..6) { val c=candidate(i); check(engine.register(c).route==OutcomeMode.SHADOW); engine.settle(c.id,c.time+1,1.0) }
    check(engine.state(key).gate==Gate.ACTIVE)
    check(engine.register(candidate(7)).route==OutcomeMode.WORKING)
    println("PASS: shadow recovery and working route")
    check(runCatching { engine.settle("unknown",1000,1.0) }.isFailure)
    check(runCatching { engine.settle(other.id,1,1.0) }.isFailure)
    check(ModePolicy.available(TradingMode.VIRTUAL) && !ModePolicy.available(TradingMode.DEMO) && !ModePolicy.available(TradingMode.LIVE))
    println("PASS: invalid settlement and execution mode guard")
}
