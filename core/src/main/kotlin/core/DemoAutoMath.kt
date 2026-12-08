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
        return round(ProtectionPolicy.desired(stage,entry,fee,first,long),tick,long)
    }
    fun improves(long:Boolean,newStop:BigDecimal,oldStop:BigDecimal)=ProtectionPolicy.improves(long,newStop,oldStop)
    fun placeable(long:Boolean,quote:BigDecimal,stop:BigDecimal)=if(long)quote>stop else quote<stop
    fun feeAdjustedStop(entry:BigDecimal,fee:BigDecimal,tick:BigDecimal,long:Boolean):BigDecimal{
        require(entry.signum()>0&&fee.signum()>=0&&fee<BigDecimal("0.01"))
        return round(ProtectionPolicy.feeBreakEven(entry,fee,long),tick,long)
    }
    fun remainingDailyRisk(limit:BigDecimal,net:BigDecimal,reserved:BigDecimal=BigDecimal.ZERO):BigDecimal{
        require(limit.signum()>0&&reserved.signum()>=0)
        return (limit+net.min(BigDecimal.ZERO)-reserved).max(BigDecimal.ZERO)
    }
    fun reservedRisk(entry:BigDecimal,stop:BigDecimal,qty:BigDecimal,fee:BigDecimal):BigDecimal{
        require(entry.signum()>0&&stop.signum()>0&&qty.signum()>0&&fee.signum()>=0)
        return qty*((entry-stop).abs()+(entry+stop)*fee)
    }
    fun riskQuantity(entry:BigDecimal,stop:BigDecimal,fee:BigDecimal,balance:BigDecimal,available:BigDecimal,maxMargin:BigDecimal,riskPercent:BigDecimal,dailyRemaining:BigDecimal,leverage:Int,exchangeCap:BigDecimal,rules:DemoSymbolRules,sizing:PositionSizing=PositionSizing.RISK):BigDecimal{
        require(leverage in 1..MAX_TRADING_LEVERAGE&&entry.signum()>0&&stop.signum()>0&&entry!=stop&&fee.signum()>=0&&fee<BigDecimal("0.01"))
        require(balance.signum()>0&&available.signum()>0&&maxMargin.signum()>0&&dailyRemaining.signum()>0&&exchangeCap.signum()>0)
        val lev=BigDecimal(leverage)
        val unitRisk=(entry-stop).abs()+(entry+stop)*fee
        val budget=if(sizing==PositionSizing.AMOUNT)dailyRemaining else minOf(balance*riskPercent.divide(BigDecimal(100)),dailyRemaining)
        val notional=minOf(BigDecimal("1000"),maxMargin*lev,exchangeCap)
        val availableQty=available.multiply(BigDecimal("0.95")).divide(entry.multiply(BigDecimal.ONE.divide(lev,24,RoundingMode.CEILING)+fee),18,RoundingMode.DOWN)
        if(sizing.exact){
            val requested=maxMargin*lev
            val q=requested.divide(entry,18,RoundingMode.DOWN)
            require(requested<=BigDecimal("1000")&&requested<=exchangeCap){"Фиксированная маржа: превышен лимит номинала (до 1000 USDT)"}
            require(q*unitRisk<=budget){"Фиксированная маржа: превышен риск на вход или дневной резерв"}
            require(q<=availableQty){"Фиксированная маржа: недостаточно свободной маржи с комиссиями"}
            require(q<=rules.maxQty){"Фиксированная маржа: превышен лимит объёма"}
            return round(q,rules.step,false)
        }
        return round(minOf(notional.divide(entry,18,RoundingMode.DOWN),budget.divide(unitRisk,18,RoundingMode.DOWN),availableQty,rules.maxQty),rules.step,false)
    }
    fun round(value:BigDecimal,step:BigDecimal,up:Boolean):BigDecimal{
        require(value.signum()>0&&step.signum()>0)
        val v=value.divide(step,0,if(up)RoundingMode.CEILING else RoundingMode.FLOOR).multiply(step).stripTrailingZeros()
        return if(v.scale()<0)v.setScale(0)else v
    }
    fun targets(qty:BigDecimal,prices:List<BigDecimal>,step:BigDecimal,minQty:BigDecimal,minNotional:BigDecimal,requested:Int=0):List<DemoTarget>{
        require(requested in 0..3)
        if(requested>0){
            require(prices.size==3&&qty.signum()>0&&step.signum()>0&&qty.remainder(step).signum()==0)
            val units=qty.divide(step,0,RoundingMode.DOWN)
            val minimum=prices.take(requested).map{maxOf(minQty.divide(step,0,RoundingMode.CEILING),minNotional.divide(it*step,0,RoundingMode.CEILING))}
            val extra=units-minimum.fold(BigDecimal.ZERO,BigDecimal::add)
            require(extra.signum()>=0){"Недостаточный объём для выбранных "+requested+" TP"}
            val share=extra.divide(BigDecimal(requested),0,RoundingMode.DOWN)
            val remainder=extra-share*BigDecimal(requested)
            return minimum.mapIndexed{i,v->DemoTarget(prices[i],(v+share+if(BigDecimal(i)<remainder)BigDecimal.ONE else BigDecimal.ZERO)*step)}
        }
        require(prices.size==3&&qty.signum()>0&&step.signum()>0&&qty.remainder(step).signum()==0)
        val third=qty.divide(BigDecimal(3),18,RoundingMode.DOWN)
        val part=if(third<step)BigDecimal.ZERO else round(third,step,false);val last=qty-part-part
        val split=listOf(DemoTarget(prices[0],part),DemoTarget(prices[1],part),DemoTarget(prices[2],last))
        if(split.all{it.qty>=minQty&&it.qty*it.price>=minNotional})return split
        require(qty>=minQty&&qty*prices.last()>=minNotional){"Объём недостаточен для выхода"}
        return listOf(DemoTarget(prices.last(),qty))
    }
}


/** DEMO-only handoff: existing position quantity and average, never a new entry. */
data class DemoHandoffPlan(val stop:BigDecimal,val targets:List<BigDecimal>,val allocation:List<DemoTarget>)
object DemoHandoff {
    fun plan(symbol:String,long:Boolean,qty:BigDecimal,average:BigDecimal,quote:BigDecimal,stop:BigDecimal,targets:List<BigDecimal>,rules:DemoSymbolRules,requested:Int):DemoHandoffPlan{
        require(qty.signum()>0&&average.signum()>0&&quote.signum()>0&&targets.size==3)
        require(qty>=rules.minQty&&qty<=rules.maxQty&&qty.remainder(rules.step).signum()==0&&qty*average<=BigDecimal("1000"))
        val sl=DemoAutoMath.round(stop,rules.tick,long)
        val tp=targets.map{DemoAutoMath.round(it,rules.tick,!long)}
        require(sl.signum()>0&&tp.all{it.signum()>0})
        require((listOf(sl)+tp).all{(rules.minPrice.signum()==0||it>=rules.minPrice)&&(rules.maxPrice.signum()==0||it<=rules.maxPrice)})
        require(if(long)sl<minOf(average,quote)&&tp.first()>maxOf(average,quote)&&tp.zipWithNext().all{it.first<it.second}
            else sl>maxOf(average,quote)&&tp.first()<minOf(average,quote)&&tp.zipWithNext().all{it.first>it.second}){"Уровни прогноза уже пройдены или не подходят к фактическому входу"}
        val allocation=DemoAutoMath.targets(qty,tp,rules.step,rules.minQty,rules.minNotional,requested)
        // Exit orders must satisfy the exchange lot/price filters; no rounding of the existing position.
        allocation.forEach{rules.validate(DemoLimitDraft(symbol,if(long)"SELL" else "BUY",it.qty,it.price))}
        require(allocation.sumOf{it.qty}.compareTo(qty)==0)
        return DemoHandoffPlan(sl,tp,allocation)
    }
}
