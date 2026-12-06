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
