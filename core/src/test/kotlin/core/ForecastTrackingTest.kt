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
    fun decimal(x:String)=x.toBigDecimal()
    val rules=VirtualSymbolRules(decimal("0.1"),decimal("0.1"),decimal("10000"),decimal("0.001"),decimal("0.001"),decimal("100"),decimal("0.001"),decimal("0.001"),decimal("50"),decimal("5"))
    val memory=RetryMemory()
    val runner=ForecastTracker(memory)
    val retry=c("book:actual-retry")
    check(runner.publish(retry,200)!=null)
    runner.onTrade("BTCUSDT",t(202,100.0),book(201,99.9,100.1),202,rules)
    check(memory.positions.isEmpty()&&memory.audit[retry.id]==VirtualEntryResult.WAITING_RETRY)
    runner.onBook("BTCUSDT",book(250,99.9,100.1),250,rules,t(249,100.0))
    check(memory.positions.isEmpty())
    runner.onBook("BTCUSDT",book(300,99.8,99.9),300,rules,t(299,99.9))
    val opened=checkNotNull(memory.positions[retry.id])
    check(opened.openedAt==300L&&opened.entry==99.9&&memory.audit[retry.id]==VirtualEntryResult.OPENED)
    runner.onBook("BTCUSDT",book(301,99.8,99.9),301,rules,t(300,99.9))
    check(memory.positions.size==1&&memory.positions[retry.id]==opened)
    runner.bookGap("BTCUSDT",301)
    check(memory.positions[retry.id]?.status==PaperStatus.UNVERIFIED)
    check(memory.tracked(retry.id)?.status==ForecastStatus.ACTIVE)
    runner.onBook("BTCUSDT",book(302,105.0,105.1),302,rules,t(302,105.0))
    check(memory.positions[retry.id]?.remaining==opened.quantity)
    check(memory.positions[retry.id]?.status==PaperStatus.UNVERIFIED)
    runner.onBook("BTCUSDT",book(303,89.0,89.1),303,rules,t(303,89.0))
    check(memory.positions[retry.id]?.status==PaperStatus.CLOSED)
    check(memory.positions[retry.id]?.closeReason=="BOOK_RECOVERY_GAP_EXIT_STOP")
    fun missed(id:String,finish:String){
        val m=RetryMemory();val tr=ForecastTracker(m);val candidate=c("book:"+id)
        check(tr.publish(candidate,200)!=null)
        tr.onTrade("BTCUSDT",t(202,100.0),null,202,rules)
        check(m.audit[candidate.id]==VirtualEntryResult.WAITING_RETRY)
        when(finish){
            "TP"->tr.onTrade("BTCUSDT",t(250,110.0))
            "SL"->tr.onTrade("BTCUSDT",t(250,89.0))
            "GAP"->tr.gap(250,"BTCUSDT")
            "DEPTH_GAP"->tr.bookGap("BTCUSDT",250)
            "EXPIRY"->tr.onEntryClock("BTCUSDT",30203)
            "DISABLE"->m.setPaperEnabled(false)
        }
        val now=if(finish=="EXPIRY")30204L else 300L
        tr.onBook("BTCUSDT",book(now,99.8,99.9),now,rules,t(now-1,99.9))
        check(m.positions.isEmpty())
        check(m.audit[candidate.id]==if(finish=="EXPIRY")VirtualEntryResult.RETRY_EXPIRED else VirtualEntryResult.RETRY_CANCELLED)
    }
    listOf("TP","SL","GAP","DEPTH_GAP","EXPIRY","DISABLE").forEach{missed(it,it)}
    println("PASS: tracker retries real snapshot, records actual time, and cancels at TP/SL/gap/expiry/disable")
}

private class RetryMemory(private val base:TrackingMemory=TrackingMemory()):TrackingLedger by base,TrackingTransaction by base,PaperTransaction{
    val positions=linkedMapOf<String,PaperPosition>()
    val audit=linkedMapOf<String,VirtualEntryResult>()
    private var enabled=true
    override fun <T> trackingTransaction(block:TrackingTransaction.()->T):T=block(this)
    override fun saveVirtualEntry(id:String,result:VirtualEntryResult){audit[id]=result}
    override fun virtualEntry(id:String)=audit[id]
    override fun paperPosition(id:String)=positions[id]
    override fun savePaperPosition(p:PaperPosition){positions[p.id]=p}
    override fun paperAccount()=PaperAccount(1000.0+positions.values.sumOf{it.realized},positions.values.sumOf{it.margin},positions.values.count{it.status==PaperStatus.OPEN},positions.values.count{it.status==PaperStatus.UNVERIFIED},positions.values.count{it.status==PaperStatus.CLOSED},positions.values.sumOf{it.fees})
    override fun paperAssetBusy(asset:String)=positions.values.any{it.asset==asset&&it.status!=PaperStatus.CLOSED}
    override fun paperPositions(limit:Int)=positions.values.take(limit)
    override fun paperEnabled()=enabled
    override fun setPaperEnabled(enabled:Boolean){this.enabled=enabled}
}
