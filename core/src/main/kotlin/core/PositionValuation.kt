package core

/** Display-only values; do not affect execution, stops or realized accounting. */
data class PositionValuation(val marketNotional:Double,val floatingGross:Double,val estimatedExitFee:Double,val estimatedTotalNet:Double)
fun freshQuote(value:Double?,ageMs:Long?,sampleElapsed:Long?,elapsedNow:Long):Double? {
    if(value==null || !value.isFinite() || value<=0 || ageMs==null || ageMs !in 0..5000 || sampleElapsed==null || sampleElapsed<0 || elapsedNow<sampleElapsed) return null
    return value.takeIf { elapsedNow-sampleElapsed<=5000-ageMs }
}
fun PaperPosition.valuation(quote:Double?):PositionValuation? {
    if(status!=PaperStatus.OPEN || quote==null || !quote.isFinite() || quote<=0 || remaining<=0)return null
    val market=quote*remaining
    val sign=if(side==Side.LONG)1 else -1
    val floating=sign*(quote-entry)*remaining
    val exitFee=market*feeRate
    return PositionValuation(market,floating,exitFee,realized+floating-exitFee)
}


/** UI-only retained value. A cached observation never becomes fresh again by being displayed. */
data class DisplayObservation<T:Any>(val value:T?,val fresh:Boolean)
fun <T:Any> displayObservation(previous:T?,current:T?):DisplayObservation<T> =
    DisplayObservation(current?:previous,current!=null)
