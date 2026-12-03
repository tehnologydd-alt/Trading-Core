package core
import java.math.BigDecimal
import java.math.RoundingMode
data class DemoTarget(val price:BigDecimal,val qty:BigDecimal)
object DemoAutoMath {
    fun round(value:BigDecimal,step:BigDecimal,up:Boolean):BigDecimal{
        require(value.signum()>0&&step.signum()>0)
        val v=value.divide(step,0,if(up)RoundingMode.CEILING else RoundingMode.FLOOR).multiply(step).stripTrailingZeros()
        return if(v.scale()<0)v.setScale(0)else v
    }
    fun targets(qty:BigDecimal,prices:List<BigDecimal>,step:BigDecimal,minQty:BigDecimal,minNotional:BigDecimal):List<DemoTarget>{
        require(prices.size==3&&qty.signum()>0&&step.signum()>0&&qty.remainder(step).signum()==0)
        val third=qty.divide(BigDecimal(3),18,RoundingMode.DOWN)
        val part=round(third,step,false);val last=qty-part-part
        val split=listOf(DemoTarget(prices[0],part),DemoTarget(prices[1],part),DemoTarget(prices[2],last))
        if(split.all{it.qty>=minQty&&it.qty*it.price>=minNotional})return split
        require(qty>=minQty&&qty*prices.last()>=minNotional){"Объём недостаточен для выхода"}
        return listOf(DemoTarget(prices.last(),qty))
    }
}
