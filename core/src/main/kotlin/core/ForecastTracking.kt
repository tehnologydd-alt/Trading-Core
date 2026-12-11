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
    fun saveQuality(id:String,value:ForecastQuality){}
    fun freezeEntryQuality(f:TrackedForecast){}
    fun entryQuality(id:String):EntryQualityDecision?=null
    fun virtualQualityPolicyMatches(id:String):Boolean=true
    fun qualityExperience(key:SignalKey,before:Long):List<WeightedExperience> = gateOutcomes(key).filter{it.time<before}.map{WeightedExperience(it,1.0)}
    fun saveCurrentQuality(id:String,value:ForecastQuality){}
    fun saveStructural(f:TrackedForecast){}
    fun saveStopTrial(f:TrackedForecast){}
    fun hasExecutionPair(id:String):Boolean=false
    fun saveExecutionPair(pair:ExecutionPair){}
    fun invalidateExecutionPairs(now:Long,asset:String?){}
    fun invalidateStopTrials(now:Long,asset:String?){}
    fun invalidateStructural(now:Long,asset:String?){}
}
interface TrackingLedger : ForecastLedger {
    fun <T> trackingTransaction(block: TrackingTransaction.() -> T): T
}
/** Single feed writer; transition and eligible outcome committed together. No SQL on unchanged ticks. */
class ForecastTracker(private val ledger: TrackingLedger, private val lifecycle: ForecastLifecycle = ForecastLifecycle(), filter: SignalFilter = SignalFilter(), private val paper: PaperEngine = PaperEngine(), private val simulatePaper:Boolean=true,private val applyFilter:Boolean=true) {
    private val coordinator=ForecastCoordinator(ledger,filter)
    private val active=linkedMapOf<String,TrackedForecast>()
    // Independent model-only comparison, never forwarded to a paper or exchange executor.
    private val structural=linkedMapOf<String,TrackedForecast>()
    private val stopTrials=linkedMapOf<String,TrackedForecast>()
    private val executionPairs=linkedMapOf<String,ExecutionPair>()
    private val pairedIds=mutableSetOf<String>()
    private data class PendingEntry(val account:Long,val asset:String)
    private val pending=linkedMapOf<String,PendingEntry>()
    private fun tryEntry(tx:PaperTransaction,f:TrackedForecast,book:BookSnapshot?,now:Long,rules:VirtualSymbolRules?,retry:Boolean=false):VirtualEntryResult=when{
        book==null||rules==null->if(!tx.paperEnabled()&&(tx as? TrackingTransaction)?.entryQuality(f.candidate.id)?.virtualAllowed!=false)VirtualEntryResult.DISABLED else VirtualEntryResult.NO_RULES_OR_BOOK
        f.stored.route==OutcomeMode.WORKING&&tx is VirtualEvidenceTransaction&&(tx as? TrackingTransaction)?.entryQuality(f.candidate.id)?.virtualAllowed==false->VirtualEvidence.openShadow(tx,f,book,now,paper,rules,retry,qualityControl=true)
        !tx.paperEnabled()->VirtualEntryResult.DISABLED
        f.stored.route==OutcomeMode.SHADOW&&tx is VirtualEvidenceTransaction->VirtualEvidence.openShadow(tx,f,book,now,paper,rules,retry)
        f.stored.route==OutcomeMode.SHADOW->VirtualEntryResult.FILTER_SHADOW
        else->paper.openFromBook(tx,f,book,now,rules,retry)
    }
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
        structural.clear()
        stopTrials.clear()
        executionPairs.clear();pairedIds.clear()
        pending.clear()
        selectedAssets=next.toSet()
    }
    @Synchronized fun gap(now: Long,asset:String?=null) {
        ledger.trackingTransaction { openTracked().filter { asset==null || it.candidate.key.asset==asset }.forEach { val next=lifecycle.gap(it,now); saveTracked(next); if(virtualEntry(it.candidate.id)==VirtualEntryResult.WAITING_RETRY)saveVirtualEntry(it.candidate.id,VirtualEntryResult.RETRY_CANCELLED); if(simulatePaper)(this as? PaperTransaction)?.let { tx -> paper.transition(tx,next) } } }
        if(simulatePaper)ledger.trackingTransaction{
            (this as? PaperTransaction)?.let{tx->tx.activePaperPositions(asset).filter{BookExecution.usesBook(it.id)&&it.status==PaperStatus.OPEN}.forEach{p->tx.savePaperPosition(p.copy(status=PaperStatus.UNVERIFIED,endedAt=maxOf(now,p.openedAt),closeReason="GAP_RECOVERY"))}}
        }
        if(simulatePaper)ledger.trackingTransaction{
            (this as? VirtualEvidenceTransaction)?.let{tx->tx.shadowPositions().filter{it.status==PaperStatus.OPEN&&(asset==null||it.asset==asset)}.forEach{p->tx.saveShadowPosition(p.copy(status=PaperStatus.UNVERIFIED,endedAt=maxOf(now,p.openedAt),closeReason="GAP_RECOVERY"))}}
        }
        ledger.trackingTransaction{invalidateStructural(now,asset);invalidateStopTrials(now,asset);invalidateExecutionPairs(now,asset)}
        if(asset==null){executionPairs.clear();pairedIds.clear()}else executionPairs.entries.removeAll{it.value.base.key.asset==asset}
        if(asset==null)stopTrials.clear() else stopTrials.entries.removeAll{it.value.candidate.key.asset==asset}
        if(asset==null)structural.clear() else structural.entries.removeAll{it.value.candidate.key.asset==asset}
        if(asset==null){active.clear();pending.clear()} else{
            active.entries.removeAll { it.value.candidate.key.asset==asset }
            pending.entries.removeAll{it.value.asset==asset}
        }
    }
    @Synchronized fun publish(c: Candidate, now: Long, quality:ForecastQuality?=null,alternative:Candidate?=null,stopAlternative:Candidate?=null): TrackedForecast? {
        if(selectedAssets?.contains(c.key.asset)==false || active.values.any { it.candidate.key==c.key }) return null
        var trial:TrackedForecast?=null
        var stopTrial:TrackedForecast?=null
        val f=ledger.trackingTransaction {
            if(tracked(c.id)!=null || forecast(c.id)!=null || (BookExecution.usesBook(c.id)&&forecast(c.id.removePrefix(BookExecution.PREFIX))!=null)) return@trackingTransaction null
            val next=lifecycle.start(coordinator.registerIn(this,c,applyFilter),now)
            saveTracked(next)
            if(quality!=null)saveQuality(c.id,quality.withWeightedExperience(if(simulatePaper)qualityExperience(c.key,quality.measured) else emptyList()))
            if(simulatePaper&&alternative!=null&&structural.size<48&&alternative.id==c.id&&alternative.key==c.key&&alternative.time==c.time&&alternative.referencePrice==c.referencePrice&&alternative.invalidation==c.invalidation&&alternative.targets!=c.targets){
                trial=lifecycle.start(next.stored.copy(candidate=alternative),now)
                saveStructural(checkNotNull(trial))
            }
            if(simulatePaper&&stopAlternative!=null&&stopTrials.size<48&&stopAlternative.id==c.id&&stopAlternative.key==c.key&&stopAlternative.time==c.time&&StructuralStop.valid(c,stopAlternative)){
                stopTrial=lifecycle.start(next.stored.copy(candidate=stopAlternative),now)
                saveStopTrial(checkNotNull(stopTrial))
            }
            next
        }
        if(f!=null){active[c.id]=f;trial?.let{structural[c.id]=it};stopTrial?.let{stopTrials[c.id]=it}}
        return f
    }
    /** Observational only. Publication snapshot and routing remain immutable. */
    @Synchronized fun refreshQuality(asset:String,now:Long,measure:(Candidate)->ForecastQuality){
        if(!simulatePaper)return
        val waiting=active.values.filter{it.candidate.key.asset==asset&&it.status==ForecastStatus.WAITING}
        if(waiting.isEmpty())return
        ledger.trackingTransaction{
            waiting.forEach{f->
                val q=measure(f.candidate)
                if(q.measured==now&&q.measured>f.publishedAt)
                    saveCurrentQuality(f.candidate.id,q.withWeightedExperience(qualityExperience(f.candidate.key,q.measured)))
            }
        }
    }
    @Synchronized fun onTrade(asset: String,t: MarketTrade,book:BookSnapshot?=null,now:Long=t.time,rules:VirtualSymbolRules?=null) {
        val comparisons=structural.values.filter{it.candidate.key.asset==asset}.map{f->
            val next=if(t.time-f.publishedAt>=2*60*60_000L)lifecycle.gap(f,t.time)else lifecycle.tick(f,t)
            f to next
        }.filter{it.first!=it.second}.map{it.second}
        val stops=stopTrials.values.filter{it.candidate.key.asset==asset}.map{f->
            val next=if(t.time-f.publishedAt>=2*60*60_000L)lifecycle.gap(f,t.time)else lifecycle.tick(f,t)
            f to next
        }.filter{it.first!=it.second}.map{it.second}
        val changed=active.values.filter { it.candidate.key.asset==asset }.map { it to lifecycle.tick(it,t) }.filter { it.first!=it.second }.map { it.second }
        val protective=active.values.filter { f ->
            if(f.candidate.key.asset!=asset||f.status!=ForecastStatus.ACTIVE)false
            else f.entry?.let { entry ->
                // Conservative fast-path: exact paper leverage and fees are evaluated inside PaperEngine.
                // TP2 must wake the protective check even if forecast hits/status did not change.
                val long=f.candidate.key.side==Side.LONG
                val crossed=if(f.hits>=2)ProtectionPolicy.stopReached(long,t.price,f.candidate.targets.first()) else f.hits>0&&ProtectionPolicy.stopReached(long,t.price,feeAdjustedEntry(entry,0.0005,f.candidate.key.side))
                liquidationReached(entry,MAX_TRADING_LEVERAGE,f.candidate.key.side,0.0005,t.price)||crossed
            }==true
        }
        if(changed.isEmpty() && protective.isEmpty() && comparisons.isEmpty() && stops.isEmpty()) return
        val added=linkedMapOf<String,PendingEntry>()
        val cancelled=mutableSetOf<String>()
        ledger.trackingTransaction {
            comparisons.forEach{saveStructural(it)}
            stops.forEach{saveStopTrial(it)}
            if(simulatePaper)(this as? PaperTransaction)?.let { tx -> protective.forEach { paper.onPrice(tx,it,t) } }
            changed.forEach { f ->
                saveTracked(f)
                if(simulatePaper)(this as? PaperTransaction)?.let { tx->
                    val opening=active[f.candidate.id]?.status==ForecastStatus.WAITING
                    if(BookExecution.usesBook(f.candidate.id)){
                        val id=f.candidate.id
                        if(opening){
                            if(f.status==ForecastStatus.ACTIVE&&f.stored.route==OutcomeMode.WORKING)freezeEntryQuality(f)
                            val result=tryEntry(tx,f,book,now,rules)
                            if(VirtualEntryWindow.retryable(result)&&VirtualEntryWindow.active(f,now)){
                                saveVirtualEntry(id,VirtualEntryResult.WAITING_RETRY)
                                added[id]=PendingEntry(tx.paperAccount().sessionId,asset)
                            }else saveVirtualEntry(id,result)
                        }else if(id in pending&&!VirtualEntryWindow.active(f,now)){
                            saveVirtualEntry(id,if(f.status==ForecastStatus.ACTIVE&&f.hits==0)VirtualEntryResult.RETRY_EXPIRED else VirtualEntryResult.RETRY_CANCELLED)
                            cancelled.add(id)
                        }
                    }else paper.transition(tx,f,opening)
                }
                if(f.netR!=null) coordinator.settleIn(this,f.candidate.id,checkNotNull(f.endedAt),f.netR)
            }
        }
        comparisons.forEach{if(it.open)structural[it.candidate.id]=it else structural.remove(it.candidate.id)}
        stops.forEach{if(it.open)stopTrials[it.candidate.id]=it else stopTrials.remove(it.candidate.id)}
        pending.putAll(added)
        cancelled.forEach{pending.remove(it)}
        changed.forEach { if(it.open) active[it.candidate.id]=it else active.remove(it.candidate.id) }
    }
    /** Missing depth is not a gap in independent public trade-based forecasts.
     * Preserve confirmed quantities, quarantine interrupted simulation evidence.
     */
    @Synchronized fun bookGap(asset:String,at:Long){
        if(!simulatePaper)return
        val cancelled=pending.filterValues{it.asset==asset}.keys.toList()
        ledger.trackingTransaction{
            val tx=this as? PaperTransaction?:return@trackingTransaction
            tx.activePaperPositions(asset).filter{BookExecution.usesBook(it.id)&&it.status==PaperStatus.OPEN}.forEach{p->
                tx.savePaperPosition(p.copy(status=PaperStatus.UNVERIFIED,endedAt=maxOf(at,p.openedAt),closeReason="GAP_RECOVERY"))
            }
            if(tx is VirtualEvidenceTransaction)tx.shadowPositions().filter{it.asset==asset&&it.status==PaperStatus.OPEN}.forEach{p->
                tx.saveShadowPosition(p.copy(status=PaperStatus.UNVERIFIED,endedAt=maxOf(at,p.openedAt),closeReason="GAP_RECOVERY"))
            }
            cancelled.forEach{id->saveVirtualEntry(id,VirtualEntryResult.RETRY_CANCELLED)}
            invalidateExecutionPairs(at,asset)
        }
        cancelled.forEach{pending.remove(it)}
        executionPairs.entries.removeAll{it.value.base.key.asset==asset}
    }
    @Synchronized fun onEntryClock(asset:String,now:Long){
        if(!simulatePaper)return
        val expired=pending.filter{(id,p)->p.asset==asset&&active[id]?.let{!VirtualEntryWindow.active(it,now)}!=false}.keys
        if(expired.isEmpty())return
        ledger.trackingTransaction{
            expired.forEach{id->saveVirtualEntry(id,if(active[id]?.let{it.status==ForecastStatus.ACTIVE&&it.hits==0}==true)VirtualEntryResult.RETRY_EXPIRED else VirtualEntryResult.RETRY_CANCELLED)}
        }
        expired.forEach{pending.remove(it)}
    }
    @Synchronized fun onBook(asset:String,book:BookSnapshot,now:Long,rules:VirtualSymbolRules?=null,latest:MarketTrade?=null){
        if(!simulatePaper)return
        onEntryClock(asset,now)
        if(!BookExecution.fresh(book,now))return
        val resolved=mutableSetOf<String>()
        ledger.trackingTransaction{
            val tx=this as? PaperTransaction?:return@trackingTransaction
            tx.activePaperPositions(asset).filter{BookExecution.usesBook(it.id)}.forEach{p->
                val c=forecast(p.id)?.candidate?:return@forEach
                val next=BookExecution.advance(p,c,book,now){fill->(tx as? VirtualEvidenceTransaction)?.appendVirtualFill(p.id,fill)}
                if(next!=p)tx.savePaperPosition(next)
            }
            if(tx is VirtualEvidenceTransaction)tx.shadowPositions().filter{it.asset==asset}.forEach{p->
                val c=forecast(p.id)?.candidate?:return@forEach
                val next=BookExecution.advance(p,c,book,now){fill->tx.appendVirtualFill(p.id,fill)}
                if(next!=p)tx.saveShadowPosition(next)
            }
            // Execute only new entries after existing positions have consumed this snapshot.
            // One candidate may use the book for a working fill; no duplicate working fill on the same snapshot.
            var workingFilled=false
            for((id,p) in pending){
                if(p.asset!=asset)continue
                val f=active[id]?:continue
                val control=entryQuality(id)?.virtualAllowed==false
                if((!control&&!tx.paperEnabled())||tx.paperAccount().sessionId!=p.account||!virtualQualityPolicyMatches(id)){
                    saveVirtualEntry(id,VirtualEntryResult.RETRY_CANCELLED);resolved.add(id);continue
                }
                if(rules==null||!VirtualEntryWindow.freshEvidence(f,book,now,latest))continue
                if(workingFilled&&f.stored.route==OutcomeMode.WORKING)continue
                val result=tryEntry(tx,f,book,now,rules,retry=true)
                if(VirtualEntryWindow.retryable(result))continue
                saveVirtualEntry(id,result);resolved.add(id)
                if(result==VirtualEntryResult.OPENED)workingFilled=true
            }
        }
        resolved.forEach{pending.remove(it)}
        compareExecution(asset,book,now,rules,latest)
    }
    private fun compareExecution(asset:String,book:BookSnapshot,now:Long,rules:VirtualSymbolRules?,latest:MarketTrade?){
        // Skip research transactions when no relevant existing pair or eligible candidate exists.
        val hasPair=executionPairs.values.any{it.base.key.asset==asset}
        val possible=rules!=null&&active.values.any{f->f.candidate.key.asset==asset&&f.candidate.id !in pairedIds&&(f.candidate.id in structural||f.candidate.id in stopTrials)&&VirtualEntryWindow.freshEvidence(f,book,now,latest)}
        if(!hasPair&&!possible)return
        val updates=mutableListOf<ExecutionPair>()
        ledger.trackingTransaction{
            val tx=this as? RiskTransaction?:return@trackingTransaction
            for(p in executionPairs.values.filter{it.base.key.asset==asset}){
                val next=PairedExecution.advance(p,book,now)
                if(next!=p){saveExecutionPair(next);updates.add(next)}
            }
            if(rules==null||!tx.paperEnabled()||executionPairs.size+updates.count{it.state=="OPEN"}>=24)return@trackingTransaction
            for(f in active.values.filter{it.candidate.key.asset==asset&&it.candidate.id !in pairedIds}){
                val id=f.candidate.id
                if(!VirtualEntryWindow.freshEvidence(f,book,now,latest))continue
                if(hasExecutionPair(id)){pairedIds.add(id);continue}
                val tp=structural[id]?.candidate
                val sl=stopTrials[id]?.candidate
                if(tp==null&&sl==null)continue
                val alt=f.candidate.copy(targets=tp?.targets?:f.candidate.targets,invalidation=sl?.invalidation?:f.candidate.invalidation)
                val trial=f.copy(stored=f.stored.copy(candidate=alt))
                if(!VirtualEntryWindow.freshEvidence(trial,book,now,latest))continue
                val p=PairedExecution.open(tx,f,alt,book,now,rules,paper)?:continue
                saveExecutionPair(p);updates.add(p)
                if(executionPairs.size+updates.count{it.state=="OPEN"}>=24)break
            }
        }
        updates.forEach{p->pairedIds.add(p.base.id);if(p.state=="OPEN")executionPairs[p.base.id]=p else executionPairs.remove(p.base.id)}
        pairedIds.retainAll(active.keys+executionPairs.keys)
    }
    @Synchronized fun recoverPaper(asset:String,t:MarketTrade): Boolean = ledger.trackingTransaction { if(!simulatePaper)return@trackingTransaction true; val tx=this as? RiskTransaction ?: return@trackingTransaction true; paper.recover(tx,asset,t); tx.uncertainPositions(asset).none{!BookExecution.usesBook(it.id)} }
    fun list(workingOnly: Boolean=true,limit: Int=100): List<TrackedForecast> = ledger.trackingTransaction { listTracked(workingOnly,limit.coerceIn(1,500)) }
}
