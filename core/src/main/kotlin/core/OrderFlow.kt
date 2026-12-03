package core

/** All quantities must use the same unit within each pair. Only a synchronized snapshot is valid. */
object OrderFlow {
    private fun normalized(a: Double,b: Double): Double? {
        require(a.isFinite() && b.isFinite() && a>=0 && b>=0)
        val scale=maxOf(a,b)
        if(scale==0.0) return null
        val x=a/scale; val y=b/scale
        return (x-y)/(x+y)
    }
    fun calculate(time: Long,bidQuantity: Double,askQuantity: Double,aggressiveBuy: Double,aggressiveSell: Double): Flow? {
        val imbalance=normalized(bidQuantity,askQuantity)?:return null
        val delta=normalized(aggressiveBuy,aggressiveSell)?:return null
        return Flow(time,imbalance,delta)
    }
}
