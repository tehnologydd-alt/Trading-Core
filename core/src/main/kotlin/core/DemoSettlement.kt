package core
import java.math.BigDecimal
data class SettlementFill(val id:String,val orderId:String,val time:Long,val side:String,val qty:BigDecimal,val pnl:BigDecimal,val fee:BigDecimal,val feeAsset:String)
data class SettlementFunding(val id:String,val time:Long,val amount:BigDecimal,val asset:String)
data class DemoSettlement(val pnl:BigDecimal,val fees:BigDecimal,val funding:BigDecimal,val opened:Long,val closed:Long,val fills:Int){
    val net get()=pnl-fees+funding
}
object DemoSettlementMath {
    /** Exact ownership, full round trip, no concurrent same-symbol fills, no mixed currencies. */
    fun calculate(entryId:String,exitIds:Set<String>,entrySide:String,executed:BigDecimal,owned:List<SettlementFill>,interval:List<SettlementFill>,funding:List<SettlementFunding>):DemoSettlement?{
        if(executed.signum()<=0||entrySide !in setOf("BUY","SELL")||entryId in exitIds)return null
        val rows=owned.distinct()
        if(rows.map{it.id}.distinct().size!=rows.size||rows.isEmpty()||rows.any{it.qty.signum()<=0||it.feeAsset!="USDT"||it.time<=0})return null
        val entries=rows.filter{it.orderId==entryId}
        val exits=rows.filter{it.orderId in exitIds}
        val exitSide=if(entrySide=="BUY")"SELL" else "BUY"
        if(entries.isEmpty()||exits.isEmpty()||entries.size+exits.size!=rows.size||entries.any{it.side!=entrySide||it.pnl.signum()!=0}||exits.any{it.side!=exitSide})return null
        if(entries.sumOf{it.qty}.compareTo(executed)!=0||exits.sumOf{it.qty}.compareTo(executed)!=0)return null
        val start=entries.minOf{it.time};val end=exits.maxOf{it.time}
        if(entries.maxOf{it.time}>exits.minOf{it.time}||end<start)return null
        if(interval.distinct().toSet()!=rows.toSet())return null
        val funds=funding.distinct()
        if(funds.map{it.id}.distinct().size!=funds.size||funds.any{it.asset!="USDT"||it.time<=start||it.time>=end})return null
        return DemoSettlement(rows.sumOf{it.pnl},rows.sumOf{it.fee},funds.sumOf{it.amount},start,end,rows.size)
    }
}
