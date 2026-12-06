package core
import kotlin.math.abs
private class TrackingMemory: TrackingLedger,TrackingTransaction {
    val forecasts=linkedMapOf<String,StoredForecast>(); val records=linkedMapOf<String,TrackedForecast>(); val results=linkedMapOf<String,Pair<SignalKey,Outcome>>()
    override fun <T> transaction(block: LedgerTransaction.()->T)=block(this)
    override fun <T> trackingTransaction(block: TrackingTransaction.()->T)=block(this)
    override fun forecast(id:String)=forecasts[id]
    override fun insertForecast(value:StoredForecast){ check(forecasts.put(value.candidate.id,value)==null) }
    override fun outcome(id:String)=results[id]?.second
    override fun insertOutcome(key:SignalKey,value:Outcome){ check(results.put(value.id,key to value)==null) }
    override fun outcomes(key:SignalKey)=results.values.filter{it.first==key}.map{it.second}
    override fun summary()=LedgerSummary(forecasts.values.count{it.route==OutcomeMode.WORKING},forecasts.values.count{it.route==OutcomeMode.SHADOW},results.size)
    override fun tracked(id:String)=records[id]
    override fun openTracked()=records.values.filter{it.open}
    override fun listTracked(workingOnly:Boolean,limit:Int)=records.values.filter{!workingOnly||it.stored.route==OutcomeMode.WORKING}.toList().takeLast(limit).reversed()
    override fun saveTracked(f:TrackedForecast){records[f.candidate.id]=f}
}
fun main(){
    val key=SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
    fun c(id:String,side:Side=Side.LONG)=Candidate(id,key.copy(side=side),100,100.0,if(side==Side.LONG)90.0 else 110.0,if(side==Side.LONG)listOf(110.0,120.0,130.0) else listOf(90.0,80.0,70.0))
    fun t(time:Long,p:Double)=MarketTrade(time,time,p,1.0,false)
    val life=ForecastLifecycle(TrackingConfig(1000,0.0005))
    val start=life.start(StoredForecast(c("a"),OutcomeMode.WORKING),200)
    check(life.tick(start,t(200,100.0))==start); check(life.tick(start,t(201,101.0))==start)
    val entry=life.tick(start,t(202,100.0)); check(entry.status==ForecastStatus.ACTIVE)
    println("PASS: publication time and observed entry only")
    val part=life.tick(entry,t(203,120.0)); check(part.hits==2 && part.open)
    val done=life.tick(part,t(204,130.0)); check(done.status==ForecastStatus.TARGETS && done.hits==3 && abs(done.netR!!-1.989)<1e-9)
    check(life.tick(done,t(205,85.0))==done)
    println("PASS: three targets and net cost calculation")
    val stop=life.tick(part,t(205,89.0)); check(stop.status==ForecastStatus.STOP && stop.hits==2 && stop.netR!!>0)
    check(life.tick(start,t(201,89.0)).status==ForecastStatus.CANCELLED)
    check(life.tick(start,t(1200,100.0)).status==ForecastStatus.EXPIRED)
    println("PASS: partial exits, stop, cancel and expiry")
    val short=life.tick(life.start(StoredForecast(c("s",Side.SHORT),OutcomeMode.WORKING),200),t(201,100.0))
    check(life.tick(short,t(202,70.0)).status==ForecastStatus.TARGETS)
    check(life.gap(entry,300).netR==null && life.gap(entry,300).status==ForecastStatus.UNVERIFIED)
    println("PASS: short and incomplete stream protection")
    val db=TrackingMemory(); val tracker=ForecastTracker(db,life,SignalFilter(FilterConfig(minBlockMs=10)))
    for(i in 1..3){ val at=i*100L+200; val id="loss$i"; check(tracker.publish(c(id),at)!=null); check(tracker.publish(c("duplicate$i"),at)==null); tracker.onTrade("BTCUSDT",t(at+1,100.0)); tracker.onTrade("BTCUSDT",t(at+2,90.0)) }
    check(db.results.size==3); check(tracker.publish(c("loss1"),600)==null)
    check(tracker.publish(c("shadow"),600)!!.stored.route==OutcomeMode.SHADOW); check(tracker.list().size==3)
    tracker.onTrade("BTCUSDT",t(601,100.0)); tracker.gap(602); check(db.results.size==3 && db.records["shadow"]!!.status==ForecastStatus.UNVERIFIED)
    println("PASS: persistent lifecycle, deduplication, blocked route and gap exclusion")
    val retryCandidate=c("book:retry")
    val retryForecast=life.tick(life.start(StoredForecast(retryCandidate,OutcomeMode.WORKING),200),t(202,100.0))
    fun book(at:Long,bid:Double,ask:Double)=BookSnapshot(at,at,listOf(Level(bid,1.0)),listOf(Level(ask,1.0)))
    check(VirtualEntryWindow.retryable(VirtualEntryResult.IOC_PRICE))
    check(!VirtualEntryWindow.retryable(VirtualEntryResult.DAILY_LOSS))
    check(!VirtualEntryWindow.retryable(VirtualEntryResult.INSUFFICIENT_BALANCE))
    check(VirtualEntryWindow.freshEvidence(retryForecast,book(300,99.8,99.9),300,t(299,99.9)))
    check(!VirtualEntryWindow.freshEvidence(retryForecast,book(201,99.8,99.9),300,t(299,99.9)))
    check(!VirtualEntryWindow.freshEvidence(retryForecast,book(30203,99.8,99.9),30203,t(30202,99.9)))
    check(!VirtualEntryWindow.freshEvidence(retryForecast.copy(hits=1),book(300,99.8,99.9),300,t(299,99.9)))
    check(!VirtualEntryWindow.freshEvidence(retryForecast,book(300,89.9,90.0),300,t(299,99.9)))
    check(!VirtualEntryWindow.freshEvidence(retryForecast,book(300,99.8,99.9),300,null))
    check(!VirtualEntryWindow.freshEvidence(retryForecast,book(300,99.8,99.9),300,t(299,110.0)))
    println("PASS: bounded virtual entry retry and fresh executable evidence")
}
