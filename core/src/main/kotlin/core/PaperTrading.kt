package core

/** Local simulation only. No exchange order or fill is implied. */
enum class PaperStatus { OPEN, CLOSED, UNVERIFIED }
data class PaperPosition(val id: String, val asset: String, val side: Side, val openedAt: Long,
    val entry: Double, val quantity: Double, val feeRate: Double, val hits: Int = 0,
    val remaining: Double = quantity, val realized: Double = -entry*quantity*feeRate,
    val fees: Double = entry*quantity*feeRate, val status: PaperStatus = PaperStatus.OPEN,
    val endedAt: Long? = null, val exit: Double? = null)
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
class PaperEngine(private val notional: Double = 100.0, private val feeRate: Double = 0.0005) {
    init { require(notional.isFinite() && notional>0 && feeRate.isFinite() && feeRate in 0.0..0.01) }
    fun transition(tx: PaperTransaction, f: TrackedForecast, allowOpen: Boolean = false) {
        val c=f.candidate
        val old=tx.paperPosition(c.id)
        if(old==null) {
            if(!allowOpen || f.stored.route!=OutcomeMode.WORKING || f.status!=ForecastStatus.ACTIVE || !tx.paperEnabled()) return
            val a=tx.paperAccount()
            if(a.uncertain>0 || tx.paperAssetBusy(c.key.asset) || a.available<notional*(1+feeRate)) return
            val entry=checkNotNull(f.entry)
            tx.savePaperPosition(PaperPosition(c.id,c.key.asset,c.key.side,checkNotNull(f.enteredAt),entry,notional/entry,feeRate))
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
            status=if(closed) PaperStatus.CLOSED else PaperStatus.OPEN,endedAt=if(closed)f.endedAt else null,exit=if(closed)f.exit else null))
    }
}
class PaperManager(private val ledger: TrackingLedger) {
    fun snapshot(): Triple<PaperAccount,List<PaperPosition>,Boolean> = ledger.trackingTransaction {
        val tx=this as PaperTransaction; Triple(tx.paperAccount(),tx.paperPositions(100),tx.paperEnabled())
    }
    fun setEnabled(enabled:Boolean) = ledger.trackingTransaction { (this as PaperTransaction).setPaperEnabled(enabled) }
}
