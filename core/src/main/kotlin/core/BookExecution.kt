package core

import kotlin.math.abs

/** Local execution model. A displayed top-20 snapshot is not a reservation or actual fill.
 * Limit targets use conservative prices; market exits use visible depth VWAP. */
enum class VirtualEntryResult {
    OPENED, SHADOW_OPENED, DISABLED, FILTER_SHADOW, NO_FRESH_BOOK, NO_RULES_OR_BOOK, INVALID_FORECAST,
    ALREADY_OPEN, BOOK_AFTER_TRADE_OR_OLD, NO_LEVEL, IOC_PRICE, UNCERTAIN_POSITION, ASSET_BUSY,
    POSITION_LIMIT, DAILY_LOSS, INSUFFICIENT_BALANCE, EXCHANGE_MINIMUM, INVALID_QUANTITY, SHADOW_LIMIT,
    WAITING_RETRY, RETRY_EXPIRED, RETRY_CANCELLED, FIXED_RISK_LIMIT, FIXED_DAILY_LIMIT, FIXED_LIQUIDITY, FIXED_SYMBOL_LIMIT, NET_RR_TOO_LOW, TRADE_LOSS_OR_TP1, PORTFOLIO_RISK, LIQUIDATION_BEFORE_STOP, TRADE_LOSS_LIMIT, QUALITY_CONTROL_OPENED
}
/** A bounded retry window after the observed model entry, never after TP1 or a stop. */
object VirtualEntryWindow{
    const val DURATION=30_000L
    fun retryable(result:VirtualEntryResult)=result in setOf(
        VirtualEntryResult.NO_FRESH_BOOK,VirtualEntryResult.NO_RULES_OR_BOOK,
        VirtualEntryResult.BOOK_AFTER_TRADE_OR_OLD,VirtualEntryResult.NO_LEVEL,
        VirtualEntryResult.IOC_PRICE,VirtualEntryResult.EXCHANGE_MINIMUM)
    fun active(f:TrackedForecast,now:Long)=f.status==ForecastStatus.ACTIVE&&f.hits==0&&
        f.enteredAt?.let{now-it in 0..DURATION}==true
    /** Interpret stale saved retry state without inventing an execution. */
    fun visibleResult(f:TrackedForecast,recorded:VirtualEntryResult?,now:Long):VirtualEntryResult?{
        if(recorded!=VirtualEntryResult.WAITING_RETRY)return recorded
        if(f.status!=ForecastStatus.ACTIVE||f.hits>0||f.enteredAt==null)return VirtualEntryResult.RETRY_CANCELLED
        if(now-f.enteredAt>DURATION)return VirtualEntryResult.RETRY_EXPIRED
        return recorded
    }
    fun inside(f:TrackedForecast,p:Double):Boolean{
        val c=f.candidate
        return p.isFinite()&&if(c.key.side==Side.LONG)p>c.invalidation&&p<c.targets.first()
            else p<c.invalidation&&p>c.targets.first()
    }
    fun freshEvidence(f:TrackedForecast,book:BookSnapshot,now:Long,trade:MarketTrade?):Boolean{
        val entered=f.enteredAt?:return false
        return active(f,now)&&BookExecution.fresh(book,now)&&book.time>entered&&trade!=null&&
            trade.time>=entered&&now-trade.time in 0..5000L&&kotlin.math.abs(book.time-trade.time)<=1000L&&
            inside(f,trade.price)&&book.bids.firstOrNull()?.let{inside(f,it.price)}==true&&
            book.asks.firstOrNull()?.let{inside(f,it.price)}==true
    }
}
object BookExecution {
    const val PREFIX="book:"
    fun usesBook(id:String)=id.startsWith(PREFIX)
    data class Fill(val qty:Double,val average:Double)
    fun fresh(book:BookSnapshot,now:Long)=now-book.time in 0..1000
    fun sweep(levels:List<Level>,quantity:Double,limit:Double?=null,buy:Boolean):Fill?{
        val f=sweepPartial(levels,quantity,limit,buy)?:return null
        return if(f.qty>=quantity*(1-1e-10))f.copy(qty=quantity)else null
    }
    fun sweepPartial(levels:List<Level>,quantity:Double,limit:Double?=null,buy:Boolean):Fill?{
        if(!quantity.isFinite()||quantity<=0)return null
        var left=quantity;var cost=0.0
        for(l in levels){
            if(limit!=null&&(if(buy)l.price>limit else l.price<limit))break
            val take=minOf(left,l.quantity)
            left-=take;cost+=take*l.price
            if(left<=quantity*1e-10)break
        }
        val done=quantity-left
        return if(done>0&&cost.isFinite())Fill(done,cost/done)else null
    }
    fun exitQuote(p:PaperPosition,book:BookSnapshot):Double?=
        sweep(if(p.side==Side.LONG)book.bids else book.asks,p.remaining,buy=p.side==Side.SHORT)?.average
    fun open(tx:PaperTransaction,f:TrackedForecast,book:BookSnapshot,now:Long,fee:Double,defaultNotional:Double,rules:VirtualSymbolRules?=null,retry:Boolean=false):VirtualEntryResult{
        val c=f.candidate
        if(!fresh(book,now))return VirtualEntryResult.NO_FRESH_BOOK
        if(f.status!=ForecastStatus.ACTIVE||f.stored.route!=OutcomeMode.WORKING)return VirtualEntryResult.INVALID_FORECAST
        if(!tx.paperEnabled())return VirtualEntryResult.DISABLED
        if(tx.paperPosition(c.id)!=null)return VirtualEntryResult.ALREADY_OPEN
        val entered=f.enteredAt?:return VirtualEntryResult.INVALID_FORECAST
        // Initial attempt uses the original synchronized snapshot. Retrying uses a new
        // observed snapshot and its timestamp, never a simulated historical fill.
        val time=if(retry){
            if(!VirtualEntryWindow.active(f,now)||book.time<=entered||rules==null)return VirtualEntryResult.INVALID_FORECAST
            book.time
        }else{
            if(book.time>entered||entered-book.time>1000)return VirtualEntryResult.BOOK_AFTER_TRADE_OR_OLD
            entered
        }
        val long=c.key.side==Side.LONG
        val level=(if(long)book.asks else book.bids).firstOrNull()?:return VirtualEntryResult.NO_LEVEL
        val entry=level.price
        // IOC limit: no purchase above or sale below the forecast entry.
        if(if(long)entry>c.referencePrice||entry<=c.invalidation else entry<c.referencePrice||entry>=c.invalidation)return VirtualEntryResult.IOC_PRICE
        val account=tx.paperAccount()
        if(account.uncertain>0)return VirtualEntryResult.UNCERTAIN_POSITION
        if(tx.paperAssetBusy(c.key.asset))return VirtualEntryResult.ASSET_BUSY
        val rt=tx as? RiskTransaction;val policy=rt?.riskPolicy()
        val leverage=policy?.leverage?:1
        if(leverage>1&&liquidationReached(entry,leverage,c.key.side,fee,c.invalidation))return VirtualEntryResult.LIQUIDATION_BEFORE_STOP
        val risk=abs(entry-c.invalidation)+fee*(entry+c.invalidation)
        val priorNet=rt?.closedNetSince(time/86_400_000*86_400_000)?:0.0
        if(policy!=null&&account.open>=policy.maxPositions)return VirtualEntryResult.POSITION_LIMIT
        if(policy!=null&&priorNet<=-policy.dailyLoss)return VirtualEntryResult.DAILY_LOSS
        val reserved=rt?.reservedOpenRisk()?:0.0
        val availableRisk=if(policy!=null)VirtualRiskBudget.remaining(policy.dailyLoss,priorNet,reserved)else Double.POSITIVE_INFINITY
        if(policy!=null&&availableRisk<=0)return VirtualEntryResult.PORTFOLIO_RISK
        val fixed=policy?.sizing?.exact==true
        val wanted=if(fixed&&policy!=null){
            val q=policy.maxNotional*leverage/entry
            if(policy.sizing==PositionSizing.FIXED_MARGIN&&q*risk>account.balance*policy.riskPercent/100+1e-9)return VirtualEntryResult.FIXED_RISK_LIMIT
            if(q*risk>policy.dailyLoss+minOf(0.0,priorNet)+1e-9)return VirtualEntryResult.FIXED_DAILY_LIMIT
            if(q*risk>availableRisk+1e-9)return VirtualEntryResult.PORTFOLIO_RISK
            if(q*entry*(1.0/leverage+fee)>account.available+1e-9)return VirtualEntryResult.INSUFFICIENT_BALANCE
            if(rules==null)return VirtualEntryResult.NO_RULES_OR_BOOK
            if(q>minOf(rules.maxQty,rules.marketMax).toDouble())return VirtualEntryResult.FIXED_SYMBOL_LIMIT
            if(q>level.quantity)return VirtualEntryResult.FIXED_LIQUIDITY
            q
        }else if(policy==null)defaultNotional/entry else minOf(policy.maxNotional*leverage/entry,account.balance*policy.riskPercent/100/risk,account.available/(entry*(1.0/leverage+fee)),availableRisk/risk)
        // Conservative partial IOC at the best level only; unfilled remainder is canceled.
        val capped=minOf(wanted,level.quantity)
        val plan=if(rules!=null)rules.allocation(capped,entry,c.targets,policy?.targetCount?:0,if(policy?.sizing==PositionSizing.AMOUNT)java.math.BigDecimal.valueOf(fee) else null,java.math.BigDecimal.valueOf(c.invalidation),0.0,(policy?.maxTradeLoss?:0.0)>0)?:return if(account.available<=0||account.balance<=0)VirtualEntryResult.INSUFFICIENT_BALANCE else VirtualEntryResult.EXCHANGE_MINIMUM else null
        val qty=plan?.sum()?:capped
        if(!qty.isFinite()||qty<=0)return VirtualEntryResult.INVALID_QUANTITY
        if(account.available+1e-9<qty*entry*(1.0/leverage+fee))return VirtualEntryResult.INSUFFICIENT_BALANCE
        if(policy!=null&&TradeBudget.refusal(long,java.math.BigDecimal.valueOf(entry),java.math.BigDecimal.valueOf(c.invalidation),(plan?:List(3){qty/3}).map{java.math.BigDecimal.valueOf(it)},c.targets.take(plan?.size?:3).map{java.math.BigDecimal.valueOf(it)},java.math.BigDecimal.valueOf(fee),policy)!=null)return VirtualEntryResult.TRADE_LOSS_LIMIT
        tx.savePaperPosition(PaperPosition(c.id,c.key.asset,c.key.side,time,entry,qty,fee,breakEven=true,leverage=leverage,targetPlan=plan))
        return VirtualEntryResult.OPENED
    }
    fun trancheFilled(p:PaperPosition,i:Int):Double{
        val planned=p.targetQuantity(i)
        if(planned<=0)return 0.0
        if(i<p.hits)return planned
        if(i>p.hits||p.status!=PaperStatus.OPEN)return 0.0
        return (p.quantity-p.remaining-(0 until i).sumOf{p.targetQuantity(it)}).coerceIn(0.0,planned)
    }
    fun advance(p:PaperPosition,c:Candidate,book:BookSnapshot,now:Long,onFill:(VirtualFill)->Unit={}):PaperPosition{
        if(p.status==PaperStatus.CLOSED||!fresh(book,now)||book.time<=p.openedAt||book.time<(p.endedAt?:0L))return p
        val long=p.side==Side.LONG
        val levels=if(long)book.bids else book.asks
        val quote=levels.firstOrNull()?.price?:return p
        val stop=virtualProtectiveStop(p,c)
        val liquidation=p.leverage>1&&liquidationReached(p.entry,p.leverage,p.side,p.feeRate,quote)
        // A data interruption is not an exit instruction. Only a previously
        // triggered, partially executed protective exit may continue unconditionally.
        val gap=p.status==PaperStatus.UNVERIFIED&&p.closeReason=="GAP_RECOVERY"
        val pending=p.status==PaperStatus.UNVERIFIED&&!gap
        val stopCrossed=ProtectionPolicy.stopReached(long,quote,stop)
        if(pending||liquidation||stopCrossed){
            val trigger=if(liquidation)"MODEL_LIQUIDATION" else if(p.stopStage>=2)"TRAIL_TP1" else if(p.stopStage==1)"BREAK_EVEN" else "STOP"
            val reason=if(pending)p.closeReason?:"GAP_EXIT_UNKNOWN" else if(gap)"GAP_EXIT_"+trigger else trigger
            val f=sweepPartial(levels,p.remaining,buy=!long)
            if(f==null)return if(pending)p else p.copy(status=PaperStatus.UNVERIFIED,endedAt=book.time,closeReason=reason)
            val fee=f.average*f.qty*p.feeRate
            val pnl=(if(long)1 else -1)*(f.average-p.entry)*f.qty-fee
            onFill(VirtualFill(book.time,reason,f.qty,f.average,fee))
            val left=(p.remaining-f.qty).coerceAtLeast(0.0)
            val complete=left<=p.quantity*1e-10
            return p.copy(status=if(complete)PaperStatus.CLOSED else PaperStatus.UNVERIFIED,remaining=if(complete)0.0 else left,realized=p.realized+pnl,fees=p.fees+fee,endedAt=book.time,exit=if(complete)f.average else null,closeReason=if(complete&&(pending||gap))"BOOK_RECOVERY_"+reason else reason)
        }
        // Fill up to visible depth. Persist the residual tranche through remaining quantity.
        // Consume liquidity within this snapshot across multiple targets; no reuse.
        var next=p
        var depth=levels.toList()
        for(i in p.hits until p.targetCount){
            val target=c.targets[i]
            if(if(long)quote<target else quote>target)break
            val due=if(i==p.targetCount-1)next.remaining else (next.remaining-(i+1 until p.targetCount).sumOf{p.targetQuantity(it)}).coerceIn(0.0,next.remaining)
            if(due<=0)break
            val fill=sweepPartial(depth,due,target,buy=!long)?:break
            val qty=fill.qty
            val complete=due-qty<=p.quantity*1e-10
            var used=qty
            depth=depth.mapNotNull{l->
                val take=if(used>0)minOf(used,l.quantity)else 0.0
                used-=take
                (l.quantity-take).takeIf{it>0}?.let{Level(l.price,it)}
            }
            val fee=qty*target*p.feeRate
            val pnl=(if(long)1 else -1)*(target-p.entry)*qty-fee
            onFill(VirtualFill(book.time,"TP"+(i+1),qty,target,fee))
            val closed=i==p.targetCount-1&&complete
            next=next.copy(hits=if(complete)i+1 else i,remaining=if(closed)0.0 else (next.remaining-qty).coerceAtLeast(0.0),realized=next.realized+pnl,fees=next.fees+fee,
                status=if(closed)PaperStatus.CLOSED else if(gap)PaperStatus.UNVERIFIED else PaperStatus.OPEN,endedAt=if(closed||gap)book.time else null,exit=if(closed)target else null,closeReason=if(closed)if(gap)"BOOK_RECOVERY_TARGETS" else "TARGETS" else if(gap)"GAP_RECOVERY" else null)
            if(!complete)break
        }
        // Advance protection only after the complete simulated tranche is filled.
        // Preserve any previously saved tighter stop on upgrade.
        if(p.targetPlan!=null&&next.status!=PaperStatus.CLOSED){
            next=next.copy(protectionStage=maxOf(p.stopStage,ProtectionPolicy.stage(next.hits)))
        }
        return next
    }
}
