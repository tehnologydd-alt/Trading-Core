package core
/** Display-only evidence: not a fill, not a reconstructed forecast result. */
object TargetObservation {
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
