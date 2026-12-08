package core
import kotlin.math.abs
fun main(){
    fun eq(a:Double,b:Double)=check(abs(a-b)<1e-8){"Expected $b, got $a"}
    val short=PaperPosition("p","BTCUSDT",Side.SHORT,1000,100.0,10.0,0.0005,leverage=10)
    eq(short.margin,100.0)
    val mark=checkNotNull(short.valuation(90.0))
    eq(mark.marketNotional,900.0);eq(mark.floatingGross,100.0);eq(mark.estimatedExitFee,0.45);eq(mark.estimatedTotalNet,99.05)
    val partial=short.copy(remaining=5.0,realized=49.275,hits=1)
    eq(partial.valuation(110.0)!!.estimatedTotalNet,49.275-50-0.275)
    eq(short.copy(side=Side.LONG).valuation(110.0)!!.floatingGross,100.0)
    check(short.copy(status=PaperStatus.UNVERIFIED).valuation(90.0)==null)
    check(short.valuation(null)==null)
    check(freshQuote(100.0,1000,10000,14000)==100.0)
    check(freshQuote(100.0,1000,10000,14001)==null)
    check(freshQuote(100.0,null,10000,10001)==null)
    check(freshQuote(100.0,0,10000,9999)==null)
    var last:Double?=null
    repeat(100){
        val received=if(it%2==0)100.0+it else null
        val visible=displayObservation(last,received)
        check(visible.value!=null)
        check(visible.fresh==(received!=null))
        if(received==null)check(visible.value==last)
        last=visible.value
    }
    check(displayObservation<Double>(null,null)==DisplayObservation<Double>(null,false))
    check(displayObservation(90.0,91.0)==DisplayObservation(91.0,true))
    check(short.valuation(freshQuote(90.0,1000,10000,14001))==null)
    val account=PaperAccount(100.0,0.0,0,0,0,0.0)
    val policy=RiskPolicy(maxNotional=10.0,riskPercent=0.7,dailyLoss=5.0,leverage=75,sizing=PositionSizing.FIXED_MARGIN)
    val d=checkNotNull(FixedMarginDiagnostics.calculate(47671.3,47482.2,0.0005,policy,account,0.0))
    eq(d.nominal,750.0);eq(d.riskBudget,0.7);eq(d.freeRequired,10.375)
    check(d.lossAtStop in 3.7..3.8)
    check(d.blockers==listOf("Риск на вход"))
    check(d.maximumMargin in 1.8..1.9&&d.maximumLeverage==14)
    eq(d.requiredRiskPercent!!,d.lossAtStop)
    val daily=checkNotNull(FixedMarginDiagnostics.calculate(47671.3,47482.2,0.0005,policy,account,-4.8))
    check("Дневной лимит" in daily.blockers&&daily.maximumMargin<1&&daily.requiredDailyLimit>8)
    val busy=checkNotNull(FixedMarginDiagnostics.calculate(47671.3,47482.2,0.0005,policy,account.copy(reserved=99.5,open=3,uncertain=1),0.0))
    check(busy.maximumMargin<1&&busy.maximumLeverage==0)
    check(busy.blockers.containsAll(listOf("Свободная маржа","Лимит позиций","Неподтверждённые позиции")))
    check(FixedMarginDiagnostics.calculate(0.0,1.0,0.0005,policy,account,0.0)==null)
    check(checkNotNull(FixedMarginDiagnostics.calculate(100.0,110.0,0.0005,policy,account.copy(balance=0.0),0.0)).requiredRiskPercent==null)
    println("PASS: position valuation, stale quotes and fixed-margin budget thresholds")
}
