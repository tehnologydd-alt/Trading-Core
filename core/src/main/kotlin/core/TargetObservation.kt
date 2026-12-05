package core
/** Display-only evidence: not a fill, not a reconstructed forecast result. */
object TargetObservation {
    enum class OrderEvidence { NOT_PLACED, UNKNOWN, OPEN, PARTIAL, FILLED, TERMINAL, STALE, INCONSISTENT }
    /** No local candle or forecast hit participates in exchange order evidence. */
    fun orderEvidence(planned:Boolean,orderId:String?,status:String?,expected:String?,executed:String?,fresh:Boolean):OrderEvidence{
        if(!planned)return OrderEvidence.NOT_PLACED
        if(orderId.isNullOrBlank()||orderId=="0"||!orderId.all{it.isDigit()}||status.isNullOrBlank())return OrderEvidence.UNKNOWN
        val qty=expected?.toBigDecimalOrNull()?:return OrderEvidence.UNKNOWN
        val done=executed?.toBigDecimalOrNull()?:return OrderEvidence.UNKNOWN
        if(qty.signum()<=0||done.signum()<0||done>qty)return OrderEvidence.INCONSISTENT
        if(status=="FILLED")return if(done.compareTo(qty)==0)OrderEvidence.FILLED else OrderEvidence.INCONSISTENT
        if(status in setOf("CANCELED","EXPIRED","EXPIRED_IN_MATCH","REJECTED"))return OrderEvidence.TERMINAL
        if(!fresh)return OrderEvidence.STALE
        return when(status){
            "NEW"->if(done.signum()==0)OrderEvidence.OPEN else OrderEvidence.INCONSISTENT
            "PARTIALLY_FILLED"->if(done.signum()>0&&done<qty)OrderEvidence.PARTIAL else OrderEvidence.INCONSISTENT
            else->OrderEvidence.UNKNOWN
        }
    }
    fun observed(side:Side,targets:List<Double>,enteredAt:Long?,bars:List<Candle>,until:Long,timeframeMs:Long):Set<Int>{
        if(enteredAt==null||timeframeMs<=0||until<enteredAt)return emptySet()
        val eligible=bars.filter{it.closeTime-timeframeMs+1>=enteredAt&&it.closeTime<=until}
        return targets.indices.filter{i->eligible.any{b->if(side==Side.LONG)b.high>=targets[i] else b.low<=targets[i]}}.toSet()
    }
    /** Closed OHLC can bound a tick result, but cannot order trades inside a boundary candle. */
    data class CandleAudit(val confirmed:Set<Int>,val possible:Set<Int>,val missing:Int,val conflict:Boolean,val expectedLast:Long?)
    fun audit(side:Side,targets:List<Double>,enteredAt:Long?,endedAt:Long?,hits:Int,bars:List<Candle>,now:Long,timeframeMs:Long=60_000L):CandleAudit{
        if(enteredAt==null||enteredAt<0||timeframeMs<=0||hits !in 0..targets.size)
            return CandleAudit(emptySet(),emptySet(),0,false,null)
        val until=endedAt?:now
        if(until<enteredAt)return CandleAudit(emptySet(),emptySet(),0,false,null)
        val first=enteredAt-enteredAt%timeframeMs+timeframeMs-1
        val last=until-until%timeframeMs+timeframeMs-1
        val expected=((last-first)/timeframeMs+1)
        val eligible=bars.filter{it.closeTime in first..last&&it.closeTime<now&&(it.closeTime-first)%timeframeMs==0L&&it.high.isFinite()&&it.low.isFinite()&&it.high>=it.low}.distinctBy{it.closeTime}
        val possible=targets.indices.filter{i->eligible.any{b->if(side==Side.LONG)b.high>=targets[i] else b.low<=targets[i]}}.toSet()
        val confirmed=observed(side,targets,enteredAt,eligible,until,timeframeMs)
        val missing=(expected-eligible.size).coerceIn(0,Int.MAX_VALUE.toLong()).toInt()
        // Only a fully covered interval can disprove a recorded touch. A boundary high/low
        // alone cannot prove whether the touch happened before entry or after exit.
        val conflict=endedAt!=null&&missing==0&&(0 until hits).any{it !in possible}
        return CandleAudit(confirmed,possible,missing,conflict,last)
    }
    /** Legacy one-order plan is TP3, not TP1. */
    fun planIndex(goal:Int,planSize:Int):Int? {
        require(goal in 0..2)
        return when(planSize){1->if(goal==2)0 else null;3->goal;else->null}
    }
}

/** Cumulative order evidence, never a delta to be added to P&L. */
data class ExchangeOrderUpdate(
    val symbol:String,val clientId:String,val orderId:String,val side:String,
    val positionSide:String,val reduceOnly:Boolean,val type:String,
    val original:String,val executed:String,val price:String,val status:String,
    val updatedAt:Long
){
    fun canReplace(previous:ExchangeOrderUpdate):Boolean{
        if(symbol!=previous.symbol||clientId!=previous.clientId||orderId!=previous.orderId||
            side!=previous.side||positionSide!=previous.positionSide||reduceOnly!=previous.reduceOnly||
            type!=previous.type||updatedAt<=previous.updatedAt||updatedAt<=0)return false
        val q=original.toBigDecimalOrNull()?:return false
        val z=executed.toBigDecimalOrNull()?:return false
        val old=previous.executed.toBigDecimalOrNull()?:return false
        val oldQ=previous.original.toBigDecimalOrNull()?:return false
        val px=price.toBigDecimalOrNull()?:return false
        val oldPx=previous.price.toBigDecimalOrNull()?:return false
        if(q.compareTo(oldQ)!=0||px.signum()<=0||px.compareTo(oldPx)!=0||z<old||old.signum()<0)return false
        if(previous.status in setOf("FILLED","CANCELED","EXPIRED","EXPIRED_IN_MATCH","REJECTED"))return false
        return TargetObservation.orderEvidence(true,orderId,status,original,executed,true) in setOf(
            TargetObservation.OrderEvidence.OPEN,TargetObservation.OrderEvidence.PARTIAL,
            TargetObservation.OrderEvidence.FILLED,TargetObservation.OrderEvidence.TERMINAL)
    }
}
