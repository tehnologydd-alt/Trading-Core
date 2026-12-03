package core
import java.math.BigDecimal
fun main(){
    fun d(s:String)=BigDecimal(s)
    check(DemoAutoMath.round(d("1.239"),d("0.01"),false).compareTo(d("1.23"))==0)
    check(DemoAutoMath.round(d("1.239"),d("0.01"),true).compareTo(d("1.24"))==0)
    val targets=DemoAutoMath.targets(d("0.010"),listOf(d("10000"),d("11000"),d("12000")),d("0.001"),d("0.001"),d("5"))
    check(targets.size==3&&targets.sumOf{it.qty}.compareTo(d("0.010"))==0)
    val small=DemoAutoMath.targets(d("0.001"),listOf(d("10000"),d("11000"),d("12000")),d("0.001"),d("0.001"),d("5"))
    check(small.size==1&&small.single().price==d("12000"))
    check(DemoAutoMath.feeAdjustedStop(d("100"),d("0.001"),d("0.01"),true).compareTo(d("100.21"))==0)
    check(DemoAutoMath.feeAdjustedStop(d("100"),d("0.001"),d("0.01"),false).compareTo(d("99.8"))==0)
    check(DemoAutoMath.remainingDailyRisk(d("30"),d("-31")).signum()==0)
    check(DemoAutoMath.remainingDailyRisk(d("30"),d("-20")).compareTo(d("10"))==0)
    check(DemoAutoMath.remainingDailyRisk(d("30"),d("20")).compareTo(d("30"))==0)
    val rules=DemoSymbolRules(d("0.001"),d("100"),d("0.001"),d("0.01"),d("100000"),d("0.01"),d("5"))
    val qty=DemoAutoMath.riskQuantity(d("100"),d("95"),d("0.001"),d("1000"),d("1000"),d("100"),d("1"),d("30"),10,d("10000"),rules)
    check(qty*(d("5")+d("195")*d("0.001"))<=d("10"))
    check(qty*d("100")<=d("1000"))
    check(DemoAutoMath.remainingDailyRisk(d("30"),d("-10"),d("12")).compareTo(d("8"))==0)
    check(DemoAutoMath.remainingDailyRisk(d("30"),d("-10"),d("21")).signum()==0)
    check(DemoAutoMath.reservedRisk(d("100"),d("95"),d("2"),d("0.001")).compareTo(d("10.390"))==0)
    println("PASS DEMO rounding, targets, portfolio daily risk, fee-adjusted stop and sizing")
}
