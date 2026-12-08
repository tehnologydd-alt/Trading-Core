package core

import java.math.BigDecimal
import java.math.RoundingMode

/** Subset of public USD-M symbol filters. No private leverage or margin constraints inferred. */
data class VirtualSymbolRules(
    val tick:BigDecimal,val minPrice:BigDecimal,val maxPrice:BigDecimal,
    val lotStep:BigDecimal,val minQty:BigDecimal,val maxQty:BigDecimal,
    val marketStep:BigDecimal,val marketMin:BigDecimal,val marketMax:BigDecimal,
    val minNotional:BigDecimal
){
    init{
        require(tick.signum()>0&&minPrice.signum()>=0&&maxPrice>minPrice)
        require(lotStep.signum()>0&&minQty.signum()>0&&maxQty>=minQty)
        require(marketStep.signum()>0&&marketMin.signum()>0&&marketMax>=marketMin&&minNotional.signum()>=0)
    }
    private fun round(v:BigDecimal,step:BigDecimal,up:Boolean)=v.divide(step,0,if(up)RoundingMode.CEILING else RoundingMode.FLOOR)*step
    private fun commonStep():BigDecimal{
        val scale=maxOf(0,lotStep.stripTrailingZeros().scale(),marketStep.stripTrailingZeros().scale())
        val a=lotStep.movePointRight(scale).toBigIntegerExact()
        val b=marketStep.movePointRight(scale).toBigIntegerExact()
        return BigDecimal(a.divide(a.gcd(b)).multiply(b),scale)
    }
    fun priceValid(p:BigDecimal)=p>=minPrice&&p<=maxPrice&&p.signum()>0&&p.remainder(tick).signum()==0
    fun normalize(c:Candidate):Candidate?{
        val long=c.key.side==Side.LONG
        val entry=round(BigDecimal.valueOf(c.referencePrice),tick,!long)
        val stop=round(BigDecimal.valueOf(c.invalidation),tick,!long)
        val targets=c.targets.map{round(BigDecimal.valueOf(it),tick,long)}
        if(!(listOf(entry,stop)+targets).all(::priceValid))return null
        if(!(if(long)stop<entry else stop>entry))return null
        if(!(listOf(entry)+targets).zipWithNext().all{(a,b)->if(long)b>a else b<a})return null
        return c.copy(referencePrice=entry.toDouble(),invalidation=stop.toDouble(),targets=targets.map{it.toDouble()})
    }
    /** Prefer the greatest feasible number of nearest targets. Use integral common-step
     * units, meet each minimum first, then distribute remaining units evenly.
     * Never increase the input quantity or borrow risk budget. */
    fun allocation(wanted:Double,entry:Double,targets:List<Double>,requested:Int=0,priorityFee:BigDecimal?=null,stop:BigDecimal?=null,minNetRR:Double=0.0,coverInitialRisk:Boolean=false):List<Double>?{
        require(requested in 0..3)
        if(!wanted.isFinite()||wanted<=0||!entry.isFinite()||entry<=0||targets.size!=3||targets.any{!it.isFinite()||it<=0})return null
        val ep=BigDecimal.valueOf(entry);val tp=targets.map{BigDecimal.valueOf(it)}
        if(!priceValid(ep)||!tp.all(::priceValid))return null
        val step=commonStep()
        val cap=minOf(BigDecimal.valueOf(wanted),maxQty,marketMax)
        val units=cap.divide(step,0,RoundingMode.DOWN)
        val total=units*step
        if(total<maxOf(minQty,marketMin)||total*ep<minNotional)return null
        if(priorityFee!=null)return PriorityTargets.allocate(total,ep,tp,priorityFee,tp.first()>ep,step,maxOf(minQty,marketMin),minNotional,requested,stop,minNetRR,coverInitialRisk)?.map{it.qty.toDouble()}
        val minimum=maxOf(minQty,marketMin).divide(step,0,RoundingMode.CEILING)
        for(n in if(requested==0) 3 downTo 1 else requested..requested){
            val need=tp.take(n).map{maxOf(minimum,minNotional.divide(it*step,0,RoundingMode.CEILING))}
            val extra=units-need.fold(BigDecimal.ZERO){x,y->x+y}
            if(extra.signum()<0)continue
            val count=BigDecimal(n)
            val share=extra.divide(count,0,RoundingMode.DOWN)
            val remainder=extra-share*count
            val result=need.mapIndexed{i,v->(v+share+if(BigDecimal(i)<remainder)BigDecimal.ONE else BigDecimal.ZERO)*step}
            if(result.any{it<minQty||it>maxQty}||result.zip(tp).any{(q,price)->q*price<minNotional})continue
            return result.map{it.toDouble()}
        }
        return null
    }
    /** Keep the existing three-equal-tranche policy. Reject instead of enlarging budget
     * when three valid orders cannot be created. */
    fun quantity(wanted:Double,entry:Double,targets:List<Double>):Double?{
        if(!wanted.isFinite()||wanted<=0||targets.size!=3)return null
        val ep=BigDecimal.valueOf(entry)
        val tp=targets.map{BigDecimal.valueOf(it)}
        if(!priceValid(ep)||!tp.all(::priceValid))return null
        val three=BigDecimal(3)
        val max= minOf(BigDecimal.valueOf(wanted),maxQty,marketMax)
        val tranche=round(max.divide(three,24,RoundingMode.DOWN),commonStep(),false)
        val total=tranche*three
        if(tranche<maxOf(minQty,marketMin)||tranche>maxQty||total>max||total*ep<minNotional||tp.any{tranche*it<minNotional})return null
        return total.toDouble().takeIf{it.isFinite()&&it>0}
    }
}
