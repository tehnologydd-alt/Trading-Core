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


/** Informational fixed-margin thresholds at an indicative entry. No execution or profile mutation. */
data class FixedMarginDiagnostic(
    val nominal:Double,val quantity:Double,val lossAtStop:Double,val entryFee:Double,
    val riskBudget:Double,val dailyRemaining:Double,val freeRequired:Double,
    val requiredRiskPercent:Double?,val requiredBalance:Double,val requiredDailyLimit:Double,
    val marginByRisk:Double,val marginByDaily:Double,val marginByFunds:Double,
    val maximumMargin:Double,val maximumLeverage:Int,val blockers:List<String>
)
object FixedMarginDiagnostics {
    fun calculate(entry:Double,stop:Double,fee:Double,policy:RiskPolicy,account:PaperAccount,dailyNet:Double):FixedMarginDiagnostic?{
        if(!entry.isFinite()||!stop.isFinite()||entry<=0||stop<=0||entry==stop||
            !fee.isFinite()||fee !in 0.0..0.01||!account.balance.isFinite()||!account.available.isFinite()||!dailyNet.isFinite())return null
        val fraction=(kotlin.math.abs(entry-stop)+fee*(entry+stop))/entry
        val lev=policy.leverage.toDouble()
        val margin=policy.maxNotional
        val nominal=margin*lev
        val quantity=nominal/entry
        val loss=nominal*fraction
        val entryFee=nominal*fee
        val riskBudget=(account.balance*policy.riskPercent/100).coerceAtLeast(0.0)
        val spent=(-dailyNet).coerceAtLeast(0.0)
        val daily=(policy.dailyLoss-spent).coerceAtLeast(0.0)
        val free=account.available.coerceAtLeast(0.0)
        val byRisk=riskBudget/(lev*fraction)
        val byDaily=daily/(lev*fraction)
        val byFunds=free/(1+lev*fee)
        val maxMargin=minOf(byRisk,byDaily,byFunds,1_000_000.0)
        val maxLev=(1..MAX_TRADING_LEVERAGE).filter{l->
            val n=margin*l
            n*fraction<=riskBudget+1e-9&&n*fraction<=daily+1e-9&&margin+n*fee<=free+1e-9
        }.lastOrNull()?:0
        val requiredRisk=if(account.balance>0)loss/account.balance*100 else null
        val requiredBalance=loss*100/policy.riskPercent
        val requiredDaily=spent+loss
        if(listOf(nominal,quantity,loss,entryFee,riskBudget,daily,byRisk,byDaily,byFunds,maxMargin,requiredBalance,requiredDaily,margin+entryFee).any{!it.isFinite()}||requiredRisk?.isFinite()==false)return null
        val blockers=buildList{
            if(loss>riskBudget+1e-9)add("Риск на вход")
            if(loss>daily+1e-9)add("Дневной лимит")
            if(margin+entryFee>free+1e-9)add("Свободная маржа")
            if(account.open>=policy.maxPositions)add("Лимит позиций")
            if(account.uncertain>0)add("Неподтверждённые позиции")
        }
        return FixedMarginDiagnostic(nominal,quantity,loss,entryFee,riskBudget,daily,margin+entryFee,requiredRisk,requiredBalance,requiredDaily,byRisk,byDaily,byFunds,maxMargin,maxLev,blockers)
    }
}
