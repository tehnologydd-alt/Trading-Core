package core
import java.math.BigDecimal
import java.math.RoundingMode
data class ExchangeTopQuote(val bid:BigDecimal,val bidQty:BigDecimal,val ask:BigDecimal,val askQty:BigDecimal,val time:Long){
    init{require(bid.signum()>0&&ask>=bid&&bidQty.signum()>0&&askQty.signum()>0&&time>0)}
    val spread get()=ask-bid
    fun exitPrice(long:Boolean)=if(long)bid else ask
    fun exitQty(long:Boolean)=if(long)bidQty else askQty
    fun fresh(serverTime:Long)=serverTime>=time&&serverTime-time<=5000
}
object ExchangePositionMath {
    fun remaining(original:String,executed:String):BigDecimal?{
        val q=original.toBigDecimalOrNull()?:return null
        val done=executed.toBigDecimalOrNull()?:return null
        if(q.signum()<0||done.signum()<0||done>q)return null
        return q-done
    }
    fun share(qty:BigDecimal,position:BigDecimal):BigDecimal?{
        if(qty.signum()<0||position.signum()<=0)return null
        return qty.multiply(BigDecimal(100)).divide(position,2,RoundingMode.HALF_UP)
    }
    fun entryNotional(qty:String,entry:String):BigDecimal?{
        val q=qty.toBigDecimalOrNull()?.abs()?:return null
        val p=entry.toBigDecimalOrNull()?.takeIf{it.signum()>0}?:return null
        return q*p
    }
    fun grossAtExit(long:Boolean,entry:BigDecimal,exit:BigDecimal,qty:BigDecimal):BigDecimal?{
        if(entry.signum()<=0||exit.signum()<=0||qty.signum()<0)return null
        return (if(long)exit-entry else entry-exit)*qty
    }
}

/** A quote is usable only within its original age budget; UI redraw does not renew it. */
data class TimedTopQuote(val quote:ExchangeTopQuote,val sampledElapsed:Long,val ageMs:Long,val updateId:Long){
    fun fresh(elapsed:Long)=ageMs in 0..5000&&elapsed>=sampledElapsed&&elapsed-sampledElapsed<=5000-ageMs
    fun follows(previous:TimedTopQuote?)=previous==null||updateId>previous.updateId&&quote.time>=previous.quote.time
}
