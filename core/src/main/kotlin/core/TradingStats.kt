package core

data class ResultStats(val count:Int=0,val wins:Int=0,val losses:Int=0,val flat:Int=0,val net:Double=0.0,val gains:Double=0.0,val lossesAbs:Double=0.0,val fees:Double=0.0) {
    val winRate:Double? get()=if(count==0) null else wins*100.0/count
    val profitFactor:Double? get()=if(lossesAbs>0) gains/lossesAbs else null
    fun add(value:Double,fee:Double=0.0):ResultStats {
        require(value.isFinite() && fee.isFinite() && fee>=0)
        return copy(count=count+1,wins=wins+(if(value>0)1 else 0),losses=losses+(if(value<0)1 else 0),flat=flat+(if(value==0.0)1 else 0),net=net+value,gains=gains+value.coerceAtLeast(0.0),lossesAbs=lossesAbs+(-value).coerceAtLeast(0.0),fees=fees+fee)
    }
}
data class MethodKey(val setup:Setup,val version:String)
data class ClosedResult(val key:MethodKey,val time:Long,val net:Double,val fees:Double)
data class BalancePoint(val time:Long,val balance:Double)
data class TradingStats(val totals:ResultStats,val byMethod:Map<MethodKey,ResultStats>,val points:List<BalancePoint>,val maxClosedDrawdown:Double,val initialBalance:Double,val deposits:Double=0.0)
class ClosedStatsBuilder(private val initial:Double=1000.0,private val maxPoints:Int=100) {
    init { require(initial.isFinite() && initial>0 && maxPoints>=2) }
    private var totals=ResultStats(); private val methods=linkedMapOf<MethodKey,ResultStats>(); private val points=java.util.ArrayDeque<BalancePoint>(); private var peak=initial; private var dd=0.0; private var last=0L
    fun add(row:ClosedResult) {
        require(row.time>0 && row.time>=last)
        if(last==0L) points.add(BalancePoint(row.time,initial))
        last=row.time; totals=totals.add(row.net,row.fees); methods[row.key]=(methods[row.key]?:ResultStats()).add(row.net,row.fees)
        val balance=initial+totals.net; peak=maxOf(peak,balance); dd=maxOf(dd,peak-balance)
        points.addLast(BalancePoint(row.time,balance)); if(points.size>maxPoints) points.removeFirst()
    }
    fun build()=TradingStats(totals,methods.toMap(),points.toList(),dd,initial)
}
data class ForecastMethodStats(val working:Map<MethodKey,ResultStats>,val shadow:Map<MethodKey,ResultStats>)
data class StatisticsSnapshot(val trading:TradingStats,val forecasts:ForecastMethodStats,val capitalCycle:CapitalCycle?=null)
interface StatisticsTransaction {
    fun statistics():StatisticsSnapshot
    fun closedPaperPage(limit:Int,offset:Int):List<PaperPosition>
    fun executionHistory(id:String):VirtualExecutionHistory?=null
}
class StatisticsManager(private val ledger:TrackingLedger) {
    fun snapshot()=ledger.trackingTransaction { (this as StatisticsTransaction).statistics() }
    fun executionHistory(ids:List<String>)=ledger.trackingTransaction{val tx=this as StatisticsTransaction;ids.mapNotNull{id->tx.executionHistory(id)?.let{id to it}}.toMap()}
    fun closedPage(offset:Int=0,limit:Int=50)=ledger.trackingTransaction { (this as StatisticsTransaction).closedPaperPage(limit.coerceIn(1,100),offset.coerceAtLeast(0)) }
}
