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
    /** Legacy one-order plan is TP3, not TP1. */
    fun planIndex(goal:Int,planSize:Int):Int? {
        require(goal in 0..2)
        return when(planSize){1->if(goal==2)0 else null;3->goal;else->null}
    }
}
