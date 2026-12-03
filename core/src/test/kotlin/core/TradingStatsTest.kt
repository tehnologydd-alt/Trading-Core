package core

import kotlin.math.abs
private fun statsNear(a:Double,b:Double)=check(abs(a-b)<1e-8){"$a != $b"}
fun main(){
    val k=MethodKey(Setup.BREAKOUT,"1"); val k2=MethodKey(Setup.BREAKOUT,"2")
    val b=ClosedStatsBuilder(1000.0,3)
    check(b.build().totals.winRate==null && b.build().points.isEmpty())
    b.add(ClosedResult(k,1,20.0,1.0)); b.add(ClosedResult(k,2,-10.0,2.0)); b.add(ClosedResult(k2,3,-15.0,3.0)); b.add(ClosedResult(k2,4,0.0,1.0))
    val s=b.build(); check(s.totals.count==4 && s.totals.wins==1 && s.totals.losses==2 && s.totals.flat==1)
    statsNear(s.totals.net,-5.0); statsNear(s.totals.fees,7.0); statsNear(s.totals.winRate!!,25.0); statsNear(s.totals.profitFactor!!,0.8); statsNear(s.maxClosedDrawdown,25.0)
    check(s.byMethod.size==2 && s.byMethod[k]!!.count==2); statsNear(s.byMethod[k2]!!.net,-15.0)
    check(s.points.size==3); statsNear(s.points.last().balance,995.0)
    check(runCatching{b.add(ClosedResult(k,2,1.0,0.0))}.isFailure)
    check(ResultStats().add(1.0).profitFactor==null)
    println("TradingStatsTest: 4 groups passed (empty, accounting, version separation, bounded curve/order)")
}
