package core
import java.math.BigDecimal
fun main(){
    fun d(s:String)=BigDecimal(s)
    val a=SettlementFill("1","10",1000,"BUY",d("0.2"),d("0"),d("0.5"),"USDT")
    val b=SettlementFill("2","20",2000,"SELL",d("0.1"),d("7"),d("0.2"),"USDT")
    val c=SettlementFill("3","30",3000,"SELL",d("0.1"),d("5.5"),d("0.28"),"USDT")
    val rows=listOf(a,b,c)
    val funding=listOf(SettlementFunding("f",2500,d("-0.12"),"USDT"))
    fun calc(owned:List<SettlementFill>,interval:List<SettlementFill> = rows, funds:List<SettlementFunding> = funding)=DemoSettlementMath.calculate("10",setOf("20","30"),"BUY",d("0.2"),owned,interval,funds)
    check(calc(rows)!!.net.compareTo(d("11.40"))==0)
    check(calc(rows+rows)!!.net.compareTo(d("11.40"))==0)
    check(calc(listOf(a,b))==null)
    check(calc(rows,rows+b.copy(id="4",orderId="99"))==null)
    check(calc(rows.map{it.copy(feeAsset="BNB")})==null)
    check(calc(rows,rows,listOf(funding.single().copy(time=1000)))==null)
    check(calc(rows+b.copy(pnl=d("9")))==null)
    println("PASS: DEMO settlement, exact volume, duplicate fills, foreign orders, currency and funding boundary")
}
