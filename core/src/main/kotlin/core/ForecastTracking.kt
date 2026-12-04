package core

/** Observation of a forecast, not an exchange fill or a trading position. */
enum class ForecastStatus { WAITING, ACTIVE, TARGETS, STOP, EXPIRED, CANCELLED, UNVERIFIED }
data class TrackedForecast(
    val stored: StoredForecast, val publishedAt: Long, val status: ForecastStatus = ForecastStatus.WAITING,
    val enteredAt: Long? = null, val entry: Double? = null, val hits: Int = 0,
    val endedAt: Long? = null, val exit: Double? = null, val netR: Double? = null
) {
    val candidate get() = stored.candidate
    val open get() = status == ForecastStatus.WAITING || status == ForecastStatus.ACTIVE
}
data class TrackingConfig(val entryTimeoutMs: Long = 15*60_000L, val feeRate: Double = 0.0005) {
    init { require(entryTimeoutMs > 0 && feeRate.isFinite() && feeRate in 0.0..0.01) }
}
class ForecastLifecycle(private val config: TrackingConfig = TrackingConfig()) {
    fun start(stored: StoredForecast, now: Long): TrackedForecast {
        val c=stored.candidate; val sign=if(c.key.side==Side.LONG) 1 else -1
        require(now>=c.time && c.targets.size==3 && (listOf(c.referencePrice,c.invalidation)+c.targets).all { it.isFinite() && it>0 })
        require(sign*(c.referencePrice-c.invalidation)>0 && (listOf(c.referencePrice)+c.targets).zipWithNext().all { (a,b)->sign*(b-a)>0 })
        return TrackedForecast(stored,now)
    }
    fun gap(f: TrackedForecast, now: Long): TrackedForecast = if(f.open) f.copy(status=ForecastStatus.UNVERIFIED,endedAt=maxOf(now,f.publishedAt,f.enteredAt?:0)) else f
    fun tick(f: TrackedForecast, t: MarketTrade): TrackedForecast {
        if(!f.open || t.time<=f.publishedAt || (f.enteredAt!=null && t.time<f.enteredAt)) return f
        val c=f.candidate; val long=c.key.side==Side.LONG; val sign=if(long) 1 else -1
        val p=t.price
        val stop=sign*(p-c.invalidation)<=0
        if(f.status==ForecastStatus.WAITING) {
            if(t.time-f.publishedAt>=config.entryTimeoutMs) return f.copy(status=ForecastStatus.EXPIRED,endedAt=t.time)
            if(stop) return f.copy(status=ForecastStatus.CANCELLED,endedAt=t.time)
            // First observed eligible trade, never use the candle that generated the signal.
            if(sign*(p-c.referencePrice)<=0) return f.copy(status=ForecastStatus.ACTIVE,enteredAt=t.time,entry=p)
            return f
        }
        val entry=checkNotNull(f.entry)
        val hits=maxOf(f.hits,c.targets.count { sign*(p-it)>=0 })
        if(!stop && hits<3) return if(hits==f.hits) f else f.copy(hits=hits)
        // Three equal hypothetical exits. Targets use their specified price, stop uses observed price.
        val exits=c.targets.take(hits)+List(3-hits){p}
        val net=exits.sumOf { sign*(it-entry)-config.feeRate*(entry+it) }/3.0
        val risk=sign*(entry-c.invalidation)
        return f.copy(status=if(hits==3) ForecastStatus.TARGETS else ForecastStatus.STOP,hits=hits,endedAt=t.time,exit=if(hits==3)c.targets.last() else p,netR=net/risk)
    }
}
interface TrackingTransaction : LedgerTransaction {
    fun tracked(id: String): TrackedForecast?
    fun openTracked(): List<TrackedForecast>
    fun listTracked(workingOnly: Boolean, limit: Int): List<TrackedForecast>
    fun saveTracked(f: TrackedForecast)
    fun saveVirtualEntry(id:String,result:VirtualEntryResult){}
    fun virtualEntry(id:String):VirtualEntryResult?=null
}
interface TrackingLedger : ForecastLedger {
    fun <T> trackingTransaction(block: TrackingTransaction.() -> T): T
}
/** Single feed writer; transition and eligible outcome committed together. No SQL on unchanged ticks. */
class ForecastTracker(private val ledger: TrackingLedger, private val lifecycle: ForecastLifecycle = ForecastLifecycle(), filter: SignalFilter = SignalFilter(), private val paper: PaperEngine = PaperEngine(), private val simulatePaper:Boolean=true,private val applyFilter:Boolean=true) {
    private val coordinator=ForecastCoordinator(ledger,filter)
    private val active=linkedMapOf<String,TrackedForecast>()
    private var selectedAssets: Set<String>? = null
    @Synchronized fun configureAssets(next:Set<String>,persist:()->Unit = {}) {
        require(next.size in 1..3 && next.all { it.matches(Regex("[A-Z0-9]{1,20}USDT")) })
        val removed=selectedAssets.orEmpty()-next
        ledger.trackingTransaction {
            require(removed.none { asset -> openTracked().any { it.candidate.key.asset==asset } || (this as? PaperTransaction)?.paperAssetBusy(asset)==true }) { "Нельзя убрать актив с незавершённым прогнозом или позицией" }
        }
        persist(); selectedAssets=next.toSet()
    }
    /** Used only with monitoring stopped and a validated database restored. */
    @Synchronized fun restoreAssetSelection(next:Set<String>,persist:()->Unit) {
        require(next.size in 1..3 && next.all{it.matches(Regex("[A-Z0-9]{1,20}USDT"))})
        persist()
        active.clear()
        selectedAssets=next.toSet()
    }
    @Synchronized fun gap(now: Long,asset:String?=null) {
        ledger.trackingTransaction { openTracked().filter { asset==null || it.candidate.key.asset==asset }.forEach { val next=lifecycle.gap(it,now); saveTracked(next); if(simulatePaper)(this as? PaperTransaction)?.let { tx -> paper.transition(tx,next) } } }
        if(simulatePaper)ledger.trackingTransaction{
            (this as? PaperTransaction)?.let{tx->tx.paperPositions(100).filter{BookExecution.usesBook(it.id)&&it.status==PaperStatus.OPEN&&(asset==null||it.asset==asset)}.forEach{p->tx.savePaperPosition(p.copy(status=PaperStatus.UNVERIFIED,endedAt=maxOf(now,p.openedAt),closeReason="GAP_RECOVERY"))}}
        }
        if(simulatePaper)ledger.trackingTransaction{
            (this as? VirtualEvidenceTransaction)?.let{tx->tx.shadowPositions().filter{it.status==PaperStatus.OPEN&&(asset==null||it.asset==asset)}.forEach{p->tx.saveShadowPosition(p.copy(status=PaperStatus.UNVERIFIED,endedAt=maxOf(now,p.openedAt),closeReason="GAP_RECOVERY"))}}
        }
        if(asset==null) active.clear() else active.entries.removeAll { it.value.candidate.key.asset==asset }
    }
    @Synchronized fun publish(c: Candidate, now: Long): TrackedForecast? {
        if(selectedAssets?.contains(c.key.asset)==false || active.values.any { it.candidate.key==c.key }) return null
        val f=ledger.trackingTransaction {
            if(tracked(c.id)!=null || forecast(c.id)!=null || (BookExecution.usesBook(c.id)&&forecast(c.id.removePrefix(BookExecution.PREFIX))!=null)) return@trackingTransaction null
            val next=lifecycle.start(coordinator.registerIn(this,c,applyFilter),now)
            saveTracked(next); next
        }
        if(f!=null) active[c.id]=f
        return f
    }
    @Synchronized fun onTrade(asset: String,t: MarketTrade,book:BookSnapshot?=null,now:Long=t.time,rules:VirtualSymbolRules?=null) {
        val changed=active.values.filter { it.candidate.key.asset==asset }.map { it to lifecycle.tick(it,t) }.filter { it.first!=it.second }.map { it.second }
        val protective=active.values.filter { f ->
            if(f.candidate.key.asset!=asset||f.status!=ForecastStatus.ACTIVE)false
            else f.entry?.let { entry ->
                // Conservative fast-path: exact paper leverage and fees are evaluated inside PaperEngine.
                // TP2 must wake the protective check even if forecast hits/status did not change.
                val long=f.candidate.key.side==Side.LONG
                val crossed=if(f.hits>=2)ProtectionPolicy.stopReached(long,t.price,f.candidate.targets.first()) else f.hits>0&&ProtectionPolicy.stopReached(long,t.price,feeAdjustedEntry(entry,0.0005,f.candidate.key.side))
                liquidationReached(entry,20,f.candidate.key.side,0.0005,t.price)||crossed
            }==true
        }
        if(changed.isEmpty() && protective.isEmpty()) return
        ledger.trackingTransaction {
            if(simulatePaper)(this as? PaperTransaction)?.let { tx -> protective.forEach { paper.onPrice(tx,it,t) } }
            changed.forEach { f ->
                saveTracked(f)
                if(simulatePaper)(this as? PaperTransaction)?.let { tx->
                    val opening=active[f.candidate.id]?.status==ForecastStatus.WAITING
                    if(BookExecution.usesBook(f.candidate.id)){
                        if(opening){
                            val result=when{
                                !tx.paperEnabled()->VirtualEntryResult.DISABLED
                                book==null->VirtualEntryResult.NO_RULES_OR_BOOK
                                f.stored.route==OutcomeMode.SHADOW&&tx is VirtualEvidenceTransaction->VirtualEvidence.openShadow(tx,f,book,now,paper,rules)
                                f.stored.route==OutcomeMode.SHADOW->VirtualEntryResult.FILTER_SHADOW
                                else->paper.openFromBook(tx,f,book,now,rules)
                            }
                            saveVirtualEntry(f.candidate.id,result)
                        }
                    }else paper.transition(tx,f,opening)
                }
                if(f.netR!=null) coordinator.settleIn(this,f.candidate.id,checkNotNull(f.endedAt),f.netR)
            }
        }
        changed.forEach { if(it.open) active[it.candidate.id]=it else active.remove(it.candidate.id) }
    }
    @Synchronized fun onBook(asset:String,book:BookSnapshot,now:Long){
        if(!simulatePaper||!BookExecution.fresh(book,now))return
        ledger.trackingTransaction{
            val tx=this as? PaperTransaction?:return@trackingTransaction
            tx.paperPositions(100).filter{it.asset==asset&&BookExecution.usesBook(it.id)&&it.status!=PaperStatus.CLOSED}.forEach{p->
                val c=forecast(p.id)?.candidate?:return@forEach
                val next=BookExecution.advance(p,c,book,now){fill->(tx as? VirtualEvidenceTransaction)?.appendVirtualFill(p.id,fill)}
                if(next!=p)tx.savePaperPosition(next)
            }
            if(tx is VirtualEvidenceTransaction)tx.shadowPositions().filter{it.asset==asset}.forEach{p->
                val c=forecast(p.id)?.candidate?:return@forEach
                val next=BookExecution.advance(p,c,book,now){fill->tx.appendVirtualFill(p.id,fill)}
                if(next!=p)tx.saveShadowPosition(next)
            }
        }
    }
    @Synchronized fun recoverPaper(asset:String,t:MarketTrade): Boolean = ledger.trackingTransaction { if(!simulatePaper)return@trackingTransaction true; val tx=this as? RiskTransaction ?: return@trackingTransaction true; paper.recover(tx,asset,t); tx.uncertainPositions(asset).none{!BookExecution.usesBook(it.id)} }
    fun list(workingOnly: Boolean=true,limit: Int=100): List<TrackedForecast> = ledger.trackingTransaction { listTracked(workingOnly,limit.coerceIn(1,500)) }
}
