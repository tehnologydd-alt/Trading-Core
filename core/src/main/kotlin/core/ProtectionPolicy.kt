package core

import java.math.BigDecimal
import java.math.RoundingMode

/** Pure protection policy shared by simulated and exchange position management.
 * The caller owns the fill/price evidence, rounding and execution. */
object ProtectionPolicy {
    fun stage(hits:Int)=hits.coerceIn(0,2)
    /** Only contiguous, fully executed tranches advance protection. */
    fun confirmedStage(full:List<Boolean>)=stage(full.takeWhile{it}.size)
    const val MAX_RETRIES=2
    const val RETRY_DELAY_MS=15_000L
    fun demoProtectionSuffixes()=listOf("s","b","c","r1","r2","f1","f2")+(1..2).flatMap{stage->(0..MAX_RETRIES).map{"d"+stage+it}}
    fun feeBreakEven(entry:BigDecimal,fee:BigDecimal,long:Boolean):BigDecimal{
        require(entry.signum()>0&&fee.signum()>=0&&fee<=BigDecimal("0.01"))
        val one=BigDecimal.ONE
        return if(long)entry.multiply(one+fee).divide(one-fee,24,RoundingMode.CEILING)
        else entry.multiply(one-fee).divide(one+fee,24,RoundingMode.FLOOR)
    }
    fun desired(stage:Int,entry:BigDecimal,fee:BigDecimal,firstTarget:BigDecimal,long:Boolean):BigDecimal{
        require(stage in 1..2&&firstTarget.signum()>0)
        val be=feeBreakEven(entry,fee,long)
        return if(stage==1)be else if(long)maxOf(be,firstTarget)else minOf(be,firstTarget)
    }
    fun improves(long:Boolean,newStop:BigDecimal,oldStop:BigDecimal)=if(long)newStop>oldStop else newStop<oldStop
    fun stopReached(long:Boolean,price:Double,stop:Double)=if(long)price<=stop else price>=stop
}
/** No exchange tick size applies to virtual simulation. The original stop is a hard floor of protection. */
fun virtualProtectiveStop(p:PaperPosition,c:Candidate):Double{
    val stage=p.stopStage
    if(stage==0)return c.invalidation
    val long=p.side==Side.LONG
    val desired=ProtectionPolicy.desired(stage,BigDecimal.valueOf(p.entry),BigDecimal.valueOf(p.feeRate),BigDecimal.valueOf(c.targets.first()),long).toDouble()
    return if(long)maxOf(c.invalidation,desired)else minOf(c.invalidation,desired)
}
