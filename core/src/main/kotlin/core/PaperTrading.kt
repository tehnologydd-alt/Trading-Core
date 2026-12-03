package core

/** Local simulation only. No exchange order or fill is implied. */
enum class PaperStatus { OPEN, CLOSED, UNVERIFIED }
data class PaperPosition(val id: String, val asset: String, val side: Side, val openedAt: Long,
    val entry: Double, val quantity: Double, val feeRate: Double, val hits: Int = 0,
    val remaining: Double = quantity, val realized: Double = -entry*quantity*feeRate,
    val fees: Double = entry*quantity*feeRate, val status: PaperStatus = PaperStatus.OPEN,
    val endedAt: Long? = null, val exit: Double? = null, val breakEven: Boolean = false, val closeReason: String? = null)
data class PaperAccount(val balance: Double, val reserved: Double, val open: Int, val uncertain: Int, val closed: Int, val fees: Double) {
    val available get() = balance-reserved
}
interface PaperTransaction {
    fun paperPosition(id: String): PaperPosition?
    fun savePaperPosition(p: PaperPosition)
    fun paperAccount(): PaperAccount
    fun paperAssetBusy(asset: String): Boolean
    fun paperPositions(limit: Int): List<PaperPosition>
    fun paperEnabled(): Boolean
    fun setPaperEnabled(enabled: Boolean)
}
data class RiskPolicy(val maxNotional: Double = 100.0, val riskPercent: Double = 1.0, val dailyLoss: Double = 30.0, val maxPositions: Int = 3, val breakEven: Boolean = true) {
    init { require(maxNotional.isFinite() && maxNotional in 1.0..1000000.0 && riskPercent.isFinite() && riskPercent in 0.1..10.0 && dailyLoss.isFinite() && dailyLoss in 1.0..1000000.0 && maxPositions in 1..20) }
}
interface RiskTransaction : PaperTransaction {
    fun riskPolicy(): RiskPolicy
    fun saveRiskPolicy(value: RiskPolicy)
    fun closedNetSince(time: Long): Double
    fun uncertainPositions(asset: String): List<PaperPosition>
}
class PaperEngine(private val notional: Double = 100.0, private val feeRate: Double = 0.0005) {
    init { require(notional.isFinite() && notional>0 && feeRate.isFinite() && feeRate in 0.0..0.01) }
    fun transition(tx: PaperTransaction, f: TrackedForecast, allowOpen: Boolean = false) {
        val c=f.candidate
        val old=tx.paperPosition(c.id)
        if(old==null) {
            if(!allowOpen || f.stored.route!=OutcomeMode.WORKING || f.status!=ForecastStatus.ACTIVE || !tx.paperEnabled()) return
            val a=tx.paperAccount()
            if(a.uncertain>0 || tx.paperAssetBusy(c.key.asset)) return
            val entry=checkNotNull(f.entry); val time=checkNotNull(f.enteredAt)
            val rt=tx as? RiskTransaction; val policy=rt?.riskPolicy()
            if(policy!=null && (a.open>=policy.maxPositions || rt.closedNetSince(time/86_400_000*86_400_000)<=-policy.dailyLoss)) return
            val unitRisk=kotlin.math.abs(entry-c.invalidation)+feeRate*(entry+c.invalidation)
            val quantity=if(policy==null) notional/entry else minOf(policy.maxNotional/entry, a.balance*policy.riskPercent/100/unitRisk, a.available/(entry*(1+feeRate)))
            if(!quantity.isFinite() || quantity<=0 || a.available+1e-9<quantity*entry*(1+feeRate)) return
            tx.savePaperPosition(PaperPosition(c.id,c.key.asset,c.key.side,time,entry,quantity,feeRate,breakEven=policy?.breakEven?:false))
            return
        }
        if(old.status!=PaperStatus.OPEN) return
        if(f.status==ForecastStatus.UNVERIFIED) {
            tx.savePaperPosition(old.copy(status=PaperStatus.UNVERIFIED,endedAt=f.endedAt)); return
        }
        val sign=if(old.side==Side.LONG) 1 else -1
        var remaining=old.remaining; var realized=old.realized; var fees=old.fees
        fun fill(price:Double, qty:Double) {
            val fee=price*qty*old.feeRate
            realized+=sign*(price-old.entry)*qty-fee; fees+=fee; remaining=(remaining-qty).coerceAtLeast(0.0)
        }
        for(i in old.hits until f.hits) fill(c.targets[i],if(i==2) remaining else minOf(remaining,old.quantity/3))
        val closed=f.status==ForecastStatus.STOP || f.status==ForecastStatus.TARGETS
        if(closed && remaining>0) fill(checkNotNull(f.exit),remaining)
        if(closed || old.hits!=f.hits) tx.savePaperPosition(old.copy(hits=f.hits,remaining=remaining,realized=realized,fees=fees,
            status=if(closed) PaperStatus.CLOSED else PaperStatus.OPEN,endedAt=if(closed)f.endedAt else null,exit=if(closed)f.exit else null,closeReason=if(closed) f.status.name else null))
    }
    // Stops protect simulated positions independently of the immutable forecast methodology.
    fun onPrice(tx: PaperTransaction, f: TrackedForecast, t: MarketTrade) {
        val p=tx.paperPosition(f.candidate.id)?:return
        if(p.status!=PaperStatus.OPEN || !p.breakEven || p.hits<1 || t.time<=p.openedAt) return
        val stop=feeAdjustedEntry(p.entry,p.feeRate,p.side)
        if(if(p.side==Side.LONG) t.price<=stop else t.price>=stop) closeRemaining(tx,p,t,"BREAK_EVEN")
    }
    fun recover(tx: RiskTransaction, asset: String, t: MarketTrade) {
        tx.uncertainPositions(asset).forEach { p -> if(t.time>=(p.endedAt?:p.openedAt)) closeRemaining(tx,p,t,"GAP_RECOVERY") }
    }
    private fun closeRemaining(tx: PaperTransaction,p:PaperPosition,t:MarketTrade,reason:String) {
        val sign=if(p.side==Side.LONG) 1 else -1
        val fee=t.price*p.remaining*p.feeRate
        tx.savePaperPosition(p.copy(remaining=0.0,realized=p.realized+sign*(t.price-p.entry)*p.remaining-fee,fees=p.fees+fee,status=PaperStatus.CLOSED,endedAt=t.time,exit=t.price,closeReason=reason))
    }
}
fun feeAdjustedEntry(entry:Double,fee:Double,side:Side):Double = if(side==Side.LONG) entry*(1+fee)/(1-fee) else entry*(1-fee)/(1+fee)
class PaperManager(private val ledger: TrackingLedger) {
    fun snapshot(): Triple<PaperAccount,List<PaperPosition>,Boolean> = ledger.trackingTransaction {
        val tx=this as PaperTransaction; Triple(tx.paperAccount(),tx.paperPositions(100),tx.paperEnabled())
    }
    fun risk() = ledger.trackingTransaction { (this as RiskTransaction).riskPolicy() }
    fun configureRisk(value: RiskPolicy) = ledger.trackingTransaction { (this as RiskTransaction).saveRiskPolicy(value) }
    fun setEnabled(enabled:Boolean) = ledger.trackingTransaction { (this as PaperTransaction).setPaperEnabled(enabled) }
}
