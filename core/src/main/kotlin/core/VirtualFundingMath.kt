package core

import kotlin.math.abs

/** Model executions, not exchange fills. Quantity is in base units, prices and fees in USDT. */
data class VirtualFill(val time:Long,val kind:String,val quantity:Double,val price:Double,val fee:Double)
data class FundingRateRow(val time:Long,val rate:Double,val mark:Double)
data class VirtualFundingCharge(val time:Long,val rate:Double,val mark:Double,val quantity:Double,val amount:Double)
data class VirtualExecutionHistory(val state:String,val reason:String,val funding:Double?,val fills:List<VirtualFill>,val charges:List<VirtualFundingCharge>)
data class VirtualFundingJob(val position:PaperPosition,val route:OutcomeMode,val fills:List<VirtualFill>)

/** Permanent ambiguity in immutable execution evidence, not a transient HTTP failure. */
class UnverifiedFundingException(message:String):IllegalArgumentException(message)
object VirtualFundingMath {
    fun executionNet(p:PaperPosition,fills:List<VirtualFill>):Double{
        val sign=if(p.side==Side.LONG)1 else -1
        return fills.sumOf{if(it.kind=="ENTRY")-it.fee else sign*(it.price-p.entry)*it.quantity-it.fee}
    }
    fun reconciledNet(p:PaperPosition,history:VirtualExecutionHistory):Double =
        executionNet(p,history.fills)+(if(history.state=="VERIFIED")history.funding?:0.0 else 0.0)
    private fun evidence(ok:Boolean,message:String){if(!ok)throw UnverifiedFundingException(message)}
    const val BOUNDARY_MS=5000L
    private fun near(a:Double,b:Double)=abs(a-b)<=1e-8*maxOf(1e-6,abs(a),abs(b))
    fun calculate(p:PaperPosition,fills:List<VirtualFill>,rates:List<FundingRateRow>):List<VirtualFundingCharge>{
        evidence(p.status==PaperStatus.CLOSED&&p.remaining==0.0&&p.endedAt!=null,"Позиция не закрыта полностью")
        val end=checkNotNull(p.endedAt)
        evidence(fills.size>=2&&fills.first().kind=="ENTRY"&&fills.first().time==p.openedAt&&fills.last().time==end,"Неполный журнал исполнения")
        evidence(fills.zipWithNext().all{(x,y)->x.time<=y.time},"Нарушена хронология исполнений")
        evidence(fills.all{it.time in p.openedAt..end&&it.quantity.isFinite()&&it.quantity>0&&it.price.isFinite()&&it.price>0&&it.fee.isFinite()&&it.fee>=0},"Некорректные сохранённые исполнения")
        evidence(fills.drop(1).none{it.kind=="ENTRY"}&&near(fills.first().quantity,p.quantity)&&near(fills.first().price,p.entry),"Вход не совпадает с журналом")
        evidence(near(fills.drop(1).sumOf{it.quantity},p.quantity)&&near(fills.sumOf{it.fee},p.fees),"Объём или комиссия не совпадают")
        val sign=if(p.side==Side.LONG)1 else -1
        val realized=executionNet(p,fills)
        evidence(near(realized,p.realized),"P&L не совпадает с журналом")
        require(rates.zipWithNext().all{(x,y)->x.time<y.time}){"Дубли funding"}
        require(rates.all{it.time in (p.openedAt-BOUNDARY_MS)..(end+BOUNDARY_MS)&&it.rate.isFinite()&&it.mark.isFinite()&&it.mark>0})
        return rates.mapNotNull{r->
            evidence(fills.none{abs(it.time-r.time)<=BOUNDARY_MS},"Исполнение около времени funding: объём неоднозначен")
            if(r.time<=p.openedAt||r.time>=end)return@mapNotNull null
            val q=p.quantity-fills.drop(1).filter{it.time<r.time}.sumOf{it.quantity}
            require(q>0&&q.isFinite())
            val amount=-sign*q*r.mark*r.rate
            require(amount.isFinite())
            VirtualFundingCharge(r.time,r.rate,r.mark,q,amount)
        }
    }
}
