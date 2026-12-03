package core
private class PolicyLedger : ForecastLedger, FilterPolicyTransaction {
    val forecasts=linkedMapOf<String,StoredForecast>(); val results=linkedMapOf<String,Pair<SignalKey,Outcome>>()
    var p=FilterPolicy(); val controls=mutableMapOf<SignalKey,FilterControl>()
    override fun <T> transaction(block: LedgerTransaction.()->T)=block(this)
    override fun forecast(id:String)=forecasts[id]
    override fun insertForecast(value:StoredForecast) { check(forecasts.putIfAbsent(value.candidate.id,value)==null) }
    override fun outcome(id:String)=results[id]?.second
    override fun insertOutcome(key:SignalKey,value:Outcome) { check(results.putIfAbsent(value.id,key to value)==null) }
    override fun outcomes(key:SignalKey)=results.values.filter { it.first==key }.map { it.second }
    override fun summary()=LedgerSummary(forecasts.values.count{it.route==OutcomeMode.WORKING},forecasts.values.count{it.route==OutcomeMode.SHADOW},results.size)
    override fun filterPolicy()=p
    override fun saveFilterPolicy(value:FilterPolicy){p=value}
    override fun filterControl(key:SignalKey)=controls[key]?:FilterControl()
    override fun saveFilterControl(key:SignalKey,value:FilterControl){controls[key]=value}
    override fun filterKeys()=forecasts.values.map{it.candidate.key}.distinct()
}
fun main(){
    val db=PolicyLedger(); val manager=FilterManager(db); var engine=ForecastCoordinator(db)
    val key=SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
    fun c(n:Int,k:SignalKey=key)=Candidate("${k.asset}-$n",k,n*100L,100.0,99.0,listOf(101.0,102.0,103.0))
    fun result(n:Int,r:Double,k:SignalKey=key):OutcomeMode { val x=c(n,k);val route=engine.register(x).route;engine.settle(x.id,x.time+1,r);return route }
    manager.configure(FilterPolicy(FilterConfig(minBlockMs=10)))
    check(result(1,-1.0)==OutcomeMode.WORKING); result(2,-1.0);check(engine.state(key).gate==Gate.WATCH);result(3,-1.0)
    check(manager.rows().single().state.reason==GateReason.LOSS_STREAK);check(manager.rows().single().route==OutcomeMode.SHADOW)
    println("PASS: durable policy routing and reason")
    engine=ForecastCoordinator(db); check(result(4,1.0)==OutcomeMode.SHADOW);result(5,1.0);result(6,1.0);check(engine.state(key).gate==Gate.ACTIVE)
    check(manager.rows().single().state.reason==GateReason.RECOVERED)
    println("PASS: automatic recovery across coordinator restart")
    manager.disable(key,true);check(result(7,1.0)==OutcomeMode.SHADOW);check(manager.rows().single().route==OutcomeMode.SHADOW)
    val other=key.copy(asset="ETHUSDT");check(result(7,-1.0,other)==OutcomeMode.WORKING)
    manager.disable(key,false);check(result(8,-1.0)==OutcomeMode.WORKING);result(9,-1.0);result(10,-1.0)
    check(engine.state(key).gate==Gate.BLOCKED);manager.reset(key);check(engine.state(key).gate==Gate.ACTIVE);check(db.outcomes(key).size==10)
    println("PASS: manual isolation, reset without history deletion")
    result(11,-1.0);result(12,-1.0);result(13,-1.0);manager.configure(manager.policy().copy(enabled=false));check(result(14,-1.0)==OutcomeMode.WORKING)
    manager.disable(key,true);check(result(15,1.0)==OutcomeMode.SHADOW);check(engine.register(c(14)).route==OutcomeMode.WORKING)
    println("PASS: global bypass, manual override, immutable existing route")
    manager.disable(key,false);manager.reset(key);manager.configure(FilterPolicy(FilterConfig(watchLosses=2,blockLosses=10,minBlockMs=10)))
    listOf(-1.0,-1.0,0.5,-1.0,-1.0).forEachIndexed { i,r->result(16+i,r) };check(engine.state(key).reason==GateReason.FOUR_OF_FIVE)
    println("PASS: four-of-five rule with net loss")
}
