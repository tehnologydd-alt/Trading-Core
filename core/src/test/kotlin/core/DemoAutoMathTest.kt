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
    println("PASS DEMO rounding and partial exit allocation")
}
