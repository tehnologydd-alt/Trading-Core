package core
fun main(){
    val bars=listOf(Candle(59999,100.0,110.0,75.0,100.0),Candle(119999,100.0,105.0,89.0,91.0),Candle(179999,91.0,95.0,79.0,81.0))
    check(TargetObservation.observed(Side.SHORT,listOf(90.0,80.0,70.0),50000,bars,119999,60000)==setOf(0))
    check(TargetObservation.observed(Side.SHORT,listOf(90.0,80.0,70.0),50000,bars,179999,60000)==setOf(0,1))
    check(TargetObservation.observed(Side.LONG,listOf(105.0,110.0,120.0),50000,bars,179999,60000)==setOf(0))
    check(TargetObservation.observed(Side.SHORT,listOf(90.0),null,bars,179999,60000).isEmpty())
    check(TargetObservation.planIndex(0,1)==null&&TargetObservation.planIndex(1,1)==null&&TargetObservation.planIndex(2,1)==0)
    check(TargetObservation.planIndex(1,3)==1)
    println("PASS: market touches exclude entry candle, legacy one-target plan maps to TP3")
}
