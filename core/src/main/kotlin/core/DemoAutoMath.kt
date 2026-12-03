package core
import java.math.BigDecimal
import java.math.RoundingMode
data class DemoTarget(val price:BigDecimal,val qty:BigDecimal)
object DemoAutoMath {
    fun replacementPrice(long:Boolean,quote:BigDecimal,desired:BigDecimal,previous:BigDecimal):BigDecimal?{
        require(quote.signum()>0&&desired.signum()>0&&previous.signum()>0)
        return when{
            improves(long,desired,previous)&&placeable(long,quote,desired)->desired
            placeable(long,quote,previous)->previous
            else->null
        }
    }
    fun touchedStage(long:Boolean,price:BigDecimal,first:BigDecimal,second:BigDecimal):Int {
        require(price.signum()>0&&first.signum()>0&&second.signum()>0)
        require(if(long)second>first else second<first)
        return if(if(long)price>=second else price<=second)2 else if(if(long)price>=first else price<=first)1 else 0
    }
    fun trailingPrice(long:Boolean,stage:Int,entry:BigDecimal,fee:BigDecimal,tick:BigDecimal,first:BigDecimal):BigDecimal{
        require(stage in 1..2)
        val be=feeAdjustedStop(entry,fee,tick,long)
        val tp=round(first,tick,long)
        return if(stage==1)be else if(long)maxOf(be,tp)else minOf(be,tp)
    }
    fun improves(long:Boolean,newStop:BigDecimal,oldStop:BigDecimal)=if(long)newStop>oldStop else newStop<oldStop
    fun placeable(long:Boolean,quote:BigDecimal,stop:BigDecimal)=if(long)quote>stop else quote<stop
    fun feeAdjustedStop(entry:BigDecimal,fee:BigDecimal,tick:BigDecimal,long:Boolean):BigDecimal{
        require(entry.signum()>0&&fee.signum()>=0&&fee<BigDecimal("0.01"))
        val one=BigDecimal.ONE
        // Use explicit precision rather than BigDecimal operator division's scale.
        val precise=if(long)entry.multiply(one+fee).divide(one-fee,24,RoundingMode.CEILING)
            else entry.multiply(one-fee).divide(one+fee,24,RoundingMode.FLOOR)
        return round(precise,tick,long)
    }
    fun remainingDailyRisk(limit:BigDecimal,net:BigDecimal,reserved:BigDecimal=BigDecimal.ZERO):BigDecimal{
        require(limit.signum()>0&&reserved.signum()>=0)
        return (limit+net.min(BigDecimal.ZERO)-reserved).max(BigDecimal.ZERO)
    }
    fun reservedRisk(entry:BigDecimal,stop:BigDecimal,qty:BigDecimal,fee:BigDecimal):BigDecimal{
        require(entry.signum()>0&&stop.signum()>0&&qty.signum()>0&&fee.signum()>=0)
        return qty*((entry-stop).abs()+(entry+stop)*fee)
    }
    fun riskQuantity(entry:BigDecimal,stop:BigDecimal,fee:BigDecimal,balance:BigDecimal,available:BigDecimal,maxMargin:BigDecimal,riskPercent:BigDecimal,dailyRemaining:BigDecimal,leverage:Int,exchangeCap:BigDecimal,rules:DemoSymbolRules):BigDecimal{
        require(leverage in 1..20&&entry.signum()>0&&stop.signum()>0&&entry!=stop&&fee.signum()>=0&&fee<BigDecimal("0.01"))
        require(balance.signum()>0&&available.signum()>0&&maxMargin.signum()>0&&dailyRemaining.signum()>0&&exchangeCap.signum()>0)
        val lev=BigDecimal(leverage)
        val unitRisk=(entry-stop).abs()+(entry+stop)*fee
        val budget=minOf(balance*riskPercent.divide(BigDecimal(100)),dailyRemaining)
        val notional=minOf(BigDecimal("1000"),maxMargin*lev,exchangeCap)
        val availableQty=available.multiply(BigDecimal("0.95")).divide(entry.multiply(BigDecimal.ONE.divide(lev,24,RoundingMode.CEILING)+fee),18,RoundingMode.DOWN)
        return round(minOf(notional.divide(entry,18,RoundingMode.DOWN),budget.divide(unitRisk,18,RoundingMode.DOWN),availableQty,rules.maxQty),rules.step,false)
    }
    fun round(value:BigDecimal,step:BigDecimal,up:Boolean):BigDecimal{
        require(value.signum()>0&&step.signum()>0)
        val v=value.divide(step,0,if(up)RoundingMode.CEILING else RoundingMode.FLOOR).multiply(step).stripTrailingZeros()
        return if(v.scale()<0)v.setScale(0)else v
    }
    fun targets(qty:BigDecimal,prices:List<BigDecimal>,step:BigDecimal,minQty:BigDecimal,minNotional:BigDecimal):List<DemoTarget>{
        require(prices.size==3&&qty.signum()>0&&step.signum()>0&&qty.remainder(step).signum()==0)
        val third=qty.divide(BigDecimal(3),18,RoundingMode.DOWN)
        val part=if(third<step)BigDecimal.ZERO else round(third,step,false);val last=qty-part-part
        val split=listOf(DemoTarget(prices[0],part),DemoTarget(prices[1],part),DemoTarget(prices[2],last))
        if(split.all{it.qty>=minQty&&it.qty*it.price>=minNotional})return split
        require(qty>=minQty&&qty*prices.last()>=minNotional){"Объём недостаточен для выхода"}
        return listOf(DemoTarget(prices.last(),qty))
    }
}
