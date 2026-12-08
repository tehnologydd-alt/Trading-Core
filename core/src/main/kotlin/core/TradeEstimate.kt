package core

import java.math.BigDecimal

/** Full-cycle hypothetical P&L, excluding funding and slippage, never execution evidence. */
data class TradeTargetEstimate(val price:BigDecimal,val qty:BigDecimal,val fee:BigDecimal,val net:BigDecimal,val cumulative:BigDecimal)
data class TradeEstimate(val targets:List<TradeTargetEstimate>,val stopNet:BigDecimal,val totalNet:BigDecimal,val totalFees:BigDecimal){
    companion object{
        fun calculate(long:Boolean,entry:BigDecimal,stop:BigDecimal,quantities:List<BigDecimal>,prices:List<BigDecimal>,fee:BigDecimal):TradeEstimate{
            require(entry.signum()>0&&stop.signum()>0&&fee.signum()>=0&&quantities.size in 1..3&&quantities.size==prices.size&&quantities.all{it.signum()>0}&&prices.all{it.signum()>0})
            val direction=if(long)BigDecimal.ONE else BigDecimal.ONE.negate()
            var total=BigDecimal.ZERO
            var fees=BigDecimal.ZERO
            val targets=prices.zip(quantities).map{(price,q)->
                val cost=(entry+price)*q*fee
                val net=(price-entry)*q*direction-cost
                total+=net;fees+=cost
                TradeTargetEstimate(price,q,cost,net,total)
            }
            val q=quantities.fold(BigDecimal.ZERO,BigDecimal::add)
            val stopNet=(stop-entry)*q*direction-(entry+stop)*q*fee
            return TradeEstimate(targets,stopNet,total,fees)
        }
    }
}


/** Read-only sizing calculator. Public filters can establish a tentative allocation, not execution. */
data class AmountPreview(val entry:BigDecimal,val stop:BigDecimal,val quantity:BigDecimal,val margin:BigDecimal,
    val nominal:BigDecimal,val entryFee:BigDecimal,val prices:List<BigDecimal>,val quantities:List<BigDecimal>,
    val estimate:TradeEstimate,val filtersChecked:Boolean)
object AmountCalculator{
    fun preview(c:Candidate,p:RiskPolicy,rules:VirtualSymbolRules?,fee:BigDecimal):AmountPreview?{
        if(!p.sizing.exact||fee.signum()<0)return null
        val normalized=if(rules!=null)rules.normalize(c)?:return null else c
        val entry=BigDecimal.valueOf(normalized.referencePrice)
        val stop=BigDecimal.valueOf(normalized.invalidation)
        if(entry.signum()<=0||stop.signum()<=0)return null
        val lev=BigDecimal(p.leverage)
        val requested=BigDecimal.valueOf(p.maxNotional)*lev
        val wanted=requested.divide(entry,18,java.math.RoundingMode.DOWN)
        if(wanted.signum()<=0)return null
        if(rules!=null&&wanted>minOf(rules.maxQty,rules.marketMax))return null
        val quantities=if(rules!=null)rules.allocation(wanted.toDouble(),entry.toDouble(),normalized.targets,p.targetCount,if(p.sizing==PositionSizing.AMOUNT)fee else null,stop,p.minNetRR,p.maxTradeLoss>0)?.map{BigDecimal.valueOf(it)}?:return null
        else if(p.sizing==PositionSizing.AMOUNT){
            PriorityTargets.allocate(wanted,entry,normalized.targets.map{BigDecimal.valueOf(it)},fee,c.key.side==Side.LONG,BigDecimal("0.000000000000000001"),BigDecimal.ZERO,BigDecimal.ZERO,p.targetCount,stop,p.minNetRR,p.maxTradeLoss>0)?.map{it.qty}?:return null
        }else {
            val n=if(p.targetCount==0)3 else p.targetCount
            val part=wanted.divide(BigDecimal(n),18,java.math.RoundingMode.DOWN)
            List(n){i->if(i==n-1)wanted-part*BigDecimal(n-1)else part}
        }
        val total=quantities.fold(BigDecimal.ZERO,BigDecimal::add)
        if(total.signum()<=0||total*entry>requested+BigDecimal("0.00000001"))return null
        val prices=normalized.targets.take(quantities.size).map{BigDecimal.valueOf(it)}
        val nominal=total*entry
        val estimate=TradeEstimate.calculate(c.key.side==Side.LONG,entry,stop,quantities,prices,fee)
        return AmountPreview(entry,stop,total,nominal.divide(lev,18,java.math.RoundingMode.DOWN),nominal,nominal*fee,prices,quantities,estimate,rules!=null)
    }
}


/** TP1 earns the most net P&L; TP2 > TP3 when feasible. Work in integer lot units.
 * Prefer three nearest targets, then two, then one in Auto; never increase size.
 * Profit weights 5:3:2 are soft preferences, not fixed quantity percentages.
 */
object PriorityTargets {
    private val zero=BigDecimal.ZERO
    private val one=BigDecimal.ONE
    private val down=java.math.RoundingMode.DOWN
    private val up=java.math.RoundingMode.CEILING
    fun allocate(qty:BigDecimal,entry:BigDecimal,prices:List<BigDecimal>,fee:BigDecimal,long:Boolean,
        step:BigDecimal,minQty:BigDecimal,minNotional:BigDecimal,requested:Int=0,stop:BigDecimal?=null,minNetRR:Double=0.0,coverInitialRisk:Boolean=false):List<DemoTarget>?{
        if(qty.signum()<=0||entry.signum()<=0||step.signum()<=0||fee.signum()<0||prices.size !in 1..3||
            requested !in 0..prices.size||prices.any{it.signum()<=0}||qty.remainder(step).signum()!=0)return null
        val units=qty.divide(step,0,down)
        val gains=prices.map{p->((if(long)p-entry else entry-p)-(entry+p)*fee)*step}
        if(coverInitialRisk&&(stop==null||stop.signum()<=0||fee>=one||(if(long)stop>=entry else stop<=entry)))return null
        val requiredFirst=if(coverInitialRisk&&stop!=null)qty*((entry-stop).abs()+(entry+stop)*fee)else zero
        var best:List<DemoTarget>?=null
        var bestNet:BigDecimal?=null
        for(n in if(requested==0)prices.size downTo 1 else requested..requested){
            if(gains.take(n).any{it.signum()<=0})continue
            val minimum=prices.take(n).map{maxOf(one,minQty.divide(step,0,up),minNotional.divide(it*step,0,up))}
            // For a given profit-scale, find the smallest feasible allocation, working backward.
            fun required(scale:BigDecimal,weights:List<Int>):List<BigDecimal>{
                val result=MutableList(n){zero}
                for(i in n-1 downTo 0){
                    val weight=BigDecimal(weights[i])
                    var need=maxOf(minimum[i],(scale*weight).divide(gains[i],0,down))
                    if(i+1<n)need=maxOf(need,(result[i+1]*gains[i+1]).divide(gains[i],0,down)+one)
                    result[i]=need
                }
                return result
            }
            // Try preferred 5:3:2 net profit, then a more balanced strictly descending
            // distribution. Never move the price levels or increase the entry quantity.
            val weights=if(stop!=null&&(minNetRR>0||coverInitialRisk))listOf(listOf(5,3,2),listOf(1,1,1))else listOf(listOf(5,3,2))
            for(w in weights){
                var chosen=required(zero,w)
                if(chosen.sumOf{it}>units)continue
                var lo=zero;var hi=units*gains.maxOrNull()!!
                repeat(64){
                    val mid=(lo+hi).divide(BigDecimal(2))
                    val trial=required(mid,w)
                    if(trial.sumOf{it}<=units){lo=mid;chosen=trial}else hi=mid
                }
                val remainder=units-chosen.sumOf{it}
                val result=chosen.mapIndexed{i,v->DemoTarget(prices[i],(v+if(i==0)remainder else zero)*step)}
                if(result.sumOf{it.qty}.compareTo(qty)!=0)continue
                if(stop==null||(minNetRR==0.0&&!coverInitialRisk))return result
                val estimate=TradeEstimate.calculate(long,entry,stop,result.map{it.qty},result.map{it.price},fee)
                if(NetRewardRisk.passes(estimate,minNetRR)&&(!coverInitialRisk||estimate.targets.first().net>=requiredFirst))return result
                if(bestNet==null||estimate.totalNet>bestNet){best=result;bestNet=estimate.totalNet}
            }
            // If the preferred profit split fails, search the integer feasible region.
            // For increasing per-lot gains, the smallest feasible first allocation
            // and then the smallest second allocation maximize total net profit.
            if(coverInitialRisk&&stop!=null){
                val exact=coveredMaximum(units,gains.take(n),minimum,requiredFirst)
                if(exact!=null){
                    val result=exact.mapIndexed{i,v->DemoTarget(prices[i],v*step)}
                    val estimate=TradeEstimate.calculate(long,entry,stop,result.map{it.qty},result.map{it.price},fee)
                    if(NetRewardRisk.passes(estimate,minNetRR)&&estimate.targets.first().net>=requiredFirst)return result
                    if(bestNet==null||estimate.totalNet>bestNet){best=result;bestNet=estimate.totalNet}
                }
            }
        }
        // Preserve the best failed plan for diagnostics and protection after any partial fill.
        // Every NEW entry caller must separately enforce NetRewardRisk.passes.
        return best
    }

    /** Exact maximum of linear net profit for one to three ordered integer tranches,
     * conditional on full first-target coverage and strictly descending net profits.
     * Prices/gains must increase in the profitable direction. */
    internal fun coveredMaximum(units:BigDecimal,g:List<BigDecimal>,m:List<BigDecimal>,risk:BigDecimal):List<BigDecimal>?{
        if(g.size !in 1..3||m.size!=g.size||g.any{it.signum()<=0}||g.zipWithNext().any{(a,b)->a>b})return null
        val first=maxOf(m[0],risk.divide(g[0],0,up))
        if(g.size==1)return if(units>=first)listOf(units)else null
        if(g.size==2){
            val q=maxOf(first,(units*g[1]).divide(g[0]+g[1],0,down)+one)
            return if(q<=units-m[1])listOf(q,units-q)else null
        }
        val minSecond=maxOf(m[1],(m[2]*g[2]).divide(g[1],0,down)+one)
        var lo=first
        var hi=units-minSecond-m[2]
        if(lo>hi)return null
        fun second(q:BigDecimal)=maxOf(minSecond,((units-q)*g[2]).divide(g[1]+g[2],0,down)+one)
        fun feasible(q:BigDecimal):Boolean{
            val b=second(q)
            return b<=units-q-m[2]&&q*g[0]>b*g[1]
        }
        if(!feasible(hi))return null
        while(lo<hi){
            val mid=(lo+hi).divide(BigDecimal(2),0,down)
            if(feasible(mid))hi=mid else lo=mid+one
        }
        val b=second(lo)
        return listOf(lo,b,units-lo-b)
    }
}


/** Capital-only illustration, independent of a forecast. No sizing or admission mutation. */
data class CapitalPreview(val margin:BigDecimal,val nominal:BigDecimal,val entryFee:BigDecimal,
    val entryFunds:BigDecimal,val minimumAvailable:BigDecimal,val availableAfter:BigDecimal?,
    val capitalSharePercent:BigDecimal?,val affordableCount:Int?,val nominalCapExceeded:Boolean,
    val exampleUpNet:BigDecimal,val exampleDownNet:BigDecimal)
object CapitalCalculator{
    fun preview(margin:BigDecimal,leverage:Int,balance:BigDecimal?,available:BigDecimal?,exchange:Boolean,fee:BigDecimal=BigDecimal("0.0005")):CapitalPreview{
        require(margin.signum()>0&&leverage in 1..MAX_TRADING_LEVERAGE&&fee.signum()>=0)
        val scale=18
        val down=java.math.RoundingMode.DOWN
        val nominal=margin*BigDecimal(leverage)
        val entryFee=nominal*fee
        val funds=margin+entryFee
        val minimum=if(exchange)funds.divide(BigDecimal("0.95"),scale,java.math.RoundingMode.CEILING)else funds
        val count=available?.max(BigDecimal.ZERO)?.divide(minimum,0,down)?.min(BigDecimal(Int.MAX_VALUE))?.toInt()
        val share=balance?.takeIf{it.signum()>0}?.let{(margin*BigDecimal(100)).divide(it,scale,down)}
        val up=BigDecimal("0.01")
        return CapitalPreview(margin,nominal,entryFee,funds,minimum,available?.minus(funds),share,count,exchange&&nominal>BigDecimal("1000"),
            nominal*(up-fee*(BigDecimal(2)+up)),nominal*(up.negate()-fee*(BigDecimal(2)-up)))
    }
}


/** Admission uses the same full-cycle, after-fee economics as the calculator. */
const val DEFAULT_MIN_NET_RR=1.5
object NetRewardRisk{
    fun ratio(e:TradeEstimate):BigDecimal?=if(e.stopNet.signum()<0)e.totalNet.divide(e.stopNet.abs(),12,java.math.RoundingMode.DOWN)else null
    fun passes(e:TradeEstimate,minimum:Double):Boolean=minimum==0.0||
        (e.stopNet.signum()<0&&e.totalNet.signum()>0&&e.totalNet>=e.stopNet.abs()*BigDecimal.valueOf(minimum))
    fun passes(long:Boolean,entry:BigDecimal,stop:BigDecimal,quantities:List<BigDecimal>,prices:List<BigDecimal>,fee:BigDecimal,minimum:Double):Boolean=
        minimum==0.0||runCatching{passes(TradeEstimate.calculate(long,entry,stop,quantities,prices,fee),minimum)}.getOrDefault(false)
    /** Exact modes have an indicative allocation at forecast entry. Risk sizing is not known
     * until preflight: reject only if even allocating everything to the best permitted target
     * cannot meet the threshold. Every actual entry is checked again with actual tranches. */
    fun publicationPasses(c:Candidate,p:RiskPolicy,rules:VirtualSymbolRules?,fee:BigDecimal=BigDecimal("0.0005")):Boolean{
        if(p.minNetRR==0.0)return true
        if(p.sizing.exact)return AmountCalculator.preview(c,p,rules,fee)?.let{passes(it.estimate,p.minNetRR)&&TradeBudget.refusal(it.estimate,p)==null}==true
        val normalized=if(rules!=null)rules.normalize(c)?:return false else c
        val ep=BigDecimal.valueOf(normalized.referencePrice)
        val sl=BigDecimal.valueOf(normalized.invalidation)
        val prices=normalized.targets.take(if(p.targetCount==0)3 else p.targetCount)
        return prices.any{tp->passes(normalized.key.side==Side.LONG,ep,sl,listOf(BigDecimal.ONE),listOf(BigDecimal.valueOf(tp)),fee,p.minNetRR)}
    }
}


/** Explicit monetary budget and first-target coverage, enabled by saving the new settings. */
object TradeBudget{
    fun refusal(e:TradeEstimate,p:RiskPolicy):String?{
        if(p.maxTradeLoss==0.0)return null
        if(e.stopNet.signum()>=0||e.stopNet.abs()>BigDecimal.valueOf(p.maxTradeLoss))return "Расчётный убыток превышает заданный лимит"
        if(e.targets.firstOrNull()?.net?.let{it>=e.stopNet.abs()}!=true)return "TP1 не покрывает исходный риск после комиссий"
        return null
    }
    fun refusal(long:Boolean,entry:BigDecimal,stop:BigDecimal,quantities:List<BigDecimal>,prices:List<BigDecimal>,fee:BigDecimal,p:RiskPolicy):String?=
        if(p.maxTradeLoss==0.0)null else runCatching{refusal(TradeEstimate.calculate(long,entry,stop,quantities,prices,fee),p)}.getOrElse{"Нет корректного плана TP/SL"}
}
