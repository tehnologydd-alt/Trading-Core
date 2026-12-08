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
        val quantities=if(rules!=null)rules.allocation(wanted.toDouble(),entry.toDouble(),normalized.targets,p.targetCount)?.map{BigDecimal.valueOf(it)}?:return null
        else {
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
