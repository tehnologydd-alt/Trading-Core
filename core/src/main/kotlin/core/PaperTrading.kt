package core

const val MAX_TRADING_LEVERAGE=75

/** Local simulation only. No exchange order or fill is implied. */
enum class PaperStatus { OPEN, CLOSED, UNVERIFIED }
data class PaperPosition(val id: String, val asset: String, val side: Side, val openedAt: Long,
    val entry: Double, val quantity: Double, val feeRate: Double, val hits: Int = 0,
    val remaining: Double = quantity, val realized: Double = -entry*quantity*feeRate,
    val fees: Double = entry*quantity*feeRate, val status: PaperStatus = PaperStatus.OPEN,
    val endedAt: Long? = null, val exit: Double? = null, val breakEven: Boolean = false, val closeReason: String? = null, val leverage: Int = 1, val targetPlan:List<Double>?=null, val protectionStage:Int=0) {
    val margin get() = entry*remaining/leverage
    val targetCount get()=targetPlan?.size?:3
    val stopStage get()=maxOf(protectionStage,ProtectionPolicy.stage(hits))
    fun targetQuantity(i:Int):Double=targetPlan?.getOrNull(i)?:if(targetPlan==null&&i in 0..2)quantity/3 else 0.0
}
data class PaperAccount(val balance: Double, val reserved: Double, val open: Int, val uncertain: Int, val closed: Int, val fees: Double, val initialBalance: Double = 1000.0, val deposits: Double = 0.0, val sessionId: Long = 1) {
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
enum class PositionSizing { RISK, FIXED_MARGIN, AMOUNT;
    val exact get()=this!=RISK
}
data class RiskPolicy(val maxNotional: Double = 100.0, val riskPercent: Double = 1.0, val dailyLoss: Double = 30.0, val maxPositions: Int = 3, val breakEven: Boolean = true, val leverage: Int = 1, val targetCount:Int=0,val sizing:PositionSizing=PositionSizing.RISK,val minNetRR:Double=0.0,val maxTradeLoss:Double=0.0) {
    init { require(maxTradeLoss.isFinite()&&maxTradeLoss in 0.0..1000000.0); require(minNetRR.isFinite()&&(minNetRR==0.0||minNetRR in 1.5..5.0)); require(targetCount in 0..3); require(maxNotional.isFinite() && maxNotional in 1.0..1000000.0 && riskPercent.isFinite() && riskPercent in 0.1..10.0 && dailyLoss.isFinite() && dailyLoss in 1.0..1000000.0 && maxPositions in 1..20 && leverage in 1..MAX_TRADING_LEVERAGE) }
}
interface RiskTransaction : PaperTransaction {
    fun riskPolicy(): RiskPolicy
    fun saveRiskPolicy(value: RiskPolicy)
    fun closedNetSince(time: Long): Double
    /** Conservative full initial loss reserve until the position is closed. Missing evidence blocks new entries. */
    fun reservedOpenRisk():Double=if(paperAccount().open==0&&paperAccount().uncertain==0)0.0 else Double.POSITIVE_INFINITY
    fun uncertainPositions(asset: String): List<PaperPosition>
}
class PaperEngine(private val notional: Double = 100.0, private val feeRate: Double = 0.0005) {
    init { require(notional.isFinite() && notional>0 && feeRate.isFinite() && feeRate in 0.0..0.01) }
    fun openFromBook(tx:PaperTransaction,f:TrackedForecast,book:BookSnapshot,now:Long,rules:VirtualSymbolRules?=null,retry:Boolean=false)=BookExecution.open(tx,f,book,now,feeRate,notional,rules,retry)
    fun transition(tx: PaperTransaction, f: TrackedForecast, allowOpen: Boolean = false) {
        val c=f.candidate
        if(BookExecution.usesBook(c.id))return
        val old=tx.paperPosition(c.id)
        if(old==null) {
            if(!allowOpen || f.stored.route!=OutcomeMode.WORKING || f.status!=ForecastStatus.ACTIVE || !tx.paperEnabled()) return
            val a=tx.paperAccount()
            if(a.uncertain>0 || tx.paperAssetBusy(c.key.asset)) return
            val entry=checkNotNull(f.entry); val time=checkNotNull(f.enteredAt)
            val rt=tx as? RiskTransaction; val policy=rt?.riskPolicy()
            if(policy!=null && (a.open>=policy.maxPositions || rt.closedNetSince(time/86_400_000*86_400_000)<=-policy.dailyLoss)) return
            val unitRisk=kotlin.math.abs(entry-c.invalidation)+feeRate*(entry+c.invalidation)
            val leverage=policy?.leverage?:1
            if(leverage>1&&liquidationReached(entry,leverage,c.key.side,feeRate,c.invalidation))return
            val remainingRisk=if(policy!=null)VirtualRiskBudget.remaining(policy.dailyLoss,rt!!.closedNetSince(time/86_400_000*86_400_000),rt.reservedOpenRisk())else Double.POSITIVE_INFINITY
            val quantity=if(policy!=null&&policy.sizing.exact){
                val q=policy.maxNotional*leverage/entry
                if((policy.sizing==PositionSizing.FIXED_MARGIN&&q*unitRisk>a.balance*policy.riskPercent/100)||q*unitRisk>remainingRisk)return
                q
            }else if(policy==null) notional/entry else minOf(policy.maxNotional*leverage/entry, a.balance*policy.riskPercent/100/unitRisk, a.available/(entry*(1.0/leverage+feeRate)),remainingRisk/unitRisk)
            if(!quantity.isFinite() || quantity<=0 || a.available+1e-9<quantity*entry*(1.0/leverage+feeRate)) return
            if(policy!=null&&!NetRewardRisk.passes(c.key.side==Side.LONG,java.math.BigDecimal.valueOf(entry),java.math.BigDecimal.valueOf(c.invalidation),List(3){java.math.BigDecimal.valueOf(quantity/3)},c.targets.map{java.math.BigDecimal.valueOf(it)},java.math.BigDecimal.valueOf(feeRate),policy.minNetRR))return
            if(policy!=null&&TradeBudget.refusal(c.key.side==Side.LONG,java.math.BigDecimal.valueOf(entry),java.math.BigDecimal.valueOf(c.invalidation),List(3){java.math.BigDecimal.valueOf(quantity/3)},c.targets.map{java.math.BigDecimal.valueOf(it)},java.math.BigDecimal.valueOf(feeRate),policy)!=null)return
            tx.savePaperPosition(PaperPosition(c.id,c.key.asset,c.key.side,time,entry,quantity,feeRate,breakEven=true,leverage=leverage))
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
        if(BookExecution.usesBook(p.id)||p.status!=PaperStatus.OPEN || t.time<=p.openedAt) return
        if(p.leverage>1 && liquidationReached(p.entry,p.leverage,p.side,p.feeRate,t.price)) { closeRemaining(tx,p,t,"MODEL_LIQUIDATION"); return }
        if(p.hits<1) return
        val stop=virtualProtectiveStop(p,f.candidate)
        if(ProtectionPolicy.stopReached(p.side==Side.LONG,t.price,stop))closeRemaining(tx,p,t,if(p.hits>=2)"TRAIL_TP1" else "BREAK_EVEN")
    }
    fun recover(tx: RiskTransaction, asset: String, t: MarketTrade) {
        tx.uncertainPositions(asset).filterNot{BookExecution.usesBook(it.id)}.forEach { p -> if(t.time>=(p.endedAt?:p.openedAt)) closeRemaining(tx,p,t,"GAP_RECOVERY") }
    }
    private fun closeRemaining(tx: PaperTransaction,p:PaperPosition,t:MarketTrade,reason:String) {
        val sign=if(p.side==Side.LONG) 1 else -1
        val fee=t.price*p.remaining*p.feeRate
        tx.savePaperPosition(p.copy(remaining=0.0,realized=p.realized+sign*(t.price-p.entry)*p.remaining-fee,fees=p.fees+fee,status=PaperStatus.CLOSED,endedAt=t.time,exit=t.price,closeReason=reason))
    }
}
// Simplified isolated-margin threshold (fixed 0.5% maintenance + exit fee); not exchange liquidation.
fun modelLiquidationPrice(entry:Double,leverage:Int,side:Side,fee:Double):Double {
    require(leverage in 1..MAX_TRADING_LEVERAGE)
    val mm=0.005+fee
    return if(side==Side.LONG) entry*(1-1.0/leverage)/(1-mm) else entry*(1+1.0/leverage)/(1+mm)
}
fun liquidationReached(entry:Double,leverage:Int,side:Side,fee:Double,price:Double):Boolean {
    val threshold=modelLiquidationPrice(entry,leverage,side,fee)
    return if(side==Side.LONG) price<=threshold else price>=threshold
}
data class ArchivedAccount(val id:Long,val initial:Double,val deposits:Double,val net:Double,val closed:Int)
interface WalletTransaction : PaperTransaction {
    fun addVirtualFunds(amount:Double)
    fun newVirtualAccount(amount:Double)
    fun archivedAccounts():List<ArchivedAccount>
}
fun validVirtualAmount(amount:Double)=amount.isFinite() && amount in 0.01..1_000_000.0
fun feeAdjustedEntry(entry:Double,fee:Double,side:Side):Double = ProtectionPolicy.feeBreakEven(java.math.BigDecimal.valueOf(entry),java.math.BigDecimal.valueOf(fee),side==Side.LONG).toDouble()
data class AutoWithdrawal(val enabled:Boolean=false,val threshold:Double=50.0,val amount:Double=50.0){
    init { require(validVirtualAmount(threshold)&&validVirtualAmount(amount)&&amount<=threshold) }
}
data class CapitalCycle(val number:Long,val startBalance:Double,val deposits:Double,val net:Double,val withdrawn:Double,val settled:Boolean){
    val returnPercent:Double? get()=if(settled&&deposits==0.0&&startBalance>0)net/startBalance*100 else null
}
interface CapitalCycleTransaction:WalletTransaction {
    fun capitalCycle():CapitalCycle
    fun autoWithdrawal():AutoWithdrawal
    fun configureAutoWithdrawal(value:AutoWithdrawal)
    fun withdrawVirtualFunds(amount:Double,automatic:Boolean=false)
    fun tryAutoWithdrawal():Boolean
}
class PaperManager(private val ledger: TrackingLedger) {
    fun cycle()=ledger.trackingTransaction { (this as CapitalCycleTransaction).capitalCycle() }
    fun autoWithdrawal()=ledger.trackingTransaction { (this as CapitalCycleTransaction).autoWithdrawal() }
    fun configureAutoWithdrawal(value:AutoWithdrawal)=ledger.trackingTransaction { (this as CapitalCycleTransaction).configureAutoWithdrawal(value) }
    fun withdraw(amount:Double)=ledger.trackingTransaction { (this as CapitalCycleTransaction).withdrawVirtualFunds(amount) }
    fun tryAutoWithdrawal()=ledger.trackingTransaction { (this as CapitalCycleTransaction).tryAutoWithdrawal() }
    fun snapshot(): Triple<PaperAccount,List<PaperPosition>,Boolean> = ledger.trackingTransaction {
        val tx=this as PaperTransaction; Triple(tx.paperAccount(),tx.paperPositions(100),tx.paperEnabled())
    }
    fun deposit(amount:Double) = ledger.trackingTransaction { require(validVirtualAmount(amount)); (this as WalletTransaction).addVirtualFunds(amount) }
    fun newAccount(amount:Double) = ledger.trackingTransaction { require(validVirtualAmount(amount)); val tx=this as WalletTransaction; val a=tx.paperAccount(); require(a.open==0 && a.uncertain==0) { "Сначала завершите открытые и непроверенные позиции" }; tx.newVirtualAccount(amount); tx.setPaperEnabled(false) }
    fun archives() = ledger.trackingTransaction { (this as WalletTransaction).archivedAccounts() }
    fun risk() = ledger.trackingTransaction { (this as RiskTransaction).riskPolicy().copy(breakEven=true) }
    fun configureRisk(value: RiskPolicy) = ledger.trackingTransaction { (this as RiskTransaction).saveRiskPolicy(value.copy(breakEven=true)) }
    fun setEnabled(enabled:Boolean) = ledger.trackingTransaction { (this as PaperTransaction).setPaperEnabled(enabled) }
}


object VirtualRiskBudget{
    fun initialLoss(p:PaperPosition,c:Candidate):Double{
        if(p.id!=c.id||p.asset!=c.key.asset||p.side!=c.key.side||!p.entry.isFinite()||p.entry<=0||!p.quantity.isFinite()||p.quantity<=0||!p.feeRate.isFinite()||p.feeRate<0||!c.invalidation.isFinite()||c.invalidation<=0)return Double.POSITIVE_INFINITY
        val loss=p.quantity*(kotlin.math.abs(p.entry-c.invalidation)+p.feeRate*(p.entry+c.invalidation))
        return if(loss.isFinite())loss else Double.POSITIVE_INFINITY
    }
    fun remaining(limit:Double,closedNet:Double,reserved:Double):Double{
        if(!limit.isFinite()||!closedNet.isFinite()||!reserved.isFinite()||reserved<0)return 0.0
        return (limit+minOf(0.0,closedNet)-reserved).coerceAtLeast(0.0)
    }
}
