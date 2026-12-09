package core

/** Separate simulated control positions. Never included in wallet, margin or user P&L. */
interface VirtualEvidenceTransaction:RiskTransaction {
    fun shadowPosition(id:String):PaperPosition?
    fun shadowPositions():List<PaperPosition>
    fun saveShadowPosition(p:PaperPosition)
    fun appendVirtualFill(id:String,fill:VirtualFill){}
}
object VirtualEvidence {
    fun result(p:PaperPosition,stored:StoredForecast):Outcome?{
        val c=stored.candidate
        if(!BookExecution.usesBook(p.id)||p.id!=c.id||p.asset!=c.key.asset||p.side!=c.key.side||
            p.status!=PaperStatus.CLOSED||p.remaining!=0.0||
            p.closeReason !in setOf("TARGETS","STOP","BREAK_EVEN","TRAIL_TP1","MODEL_LIQUIDATION"))return null
        val time=p.endedAt?:return null
        if(time<p.openedAt||p.openedAt<c.time)return null
        val risk=p.quantity*(kotlin.math.abs(p.entry-c.invalidation)+p.feeRate*(p.entry+c.invalidation))
        if(!risk.isFinite()||risk<=0||!p.realized.isFinite())return null
        return Outcome(p.id,time,p.realized/risk,stored.route)
    }
    fun openShadow(tx:VirtualEvidenceTransaction,f:TrackedForecast,book:BookSnapshot,now:Long,paper:PaperEngine,rules:VirtualSymbolRules?=null,retry:Boolean=false,qualityControl:Boolean=false):VirtualEntryResult{
        if(if(qualityControl)f.stored.route!=OutcomeMode.WORKING else f.stored.route!=OutcomeMode.SHADOW)return VirtualEntryResult.INVALID_FORECAST
        if(!qualityControl&&!tx.paperEnabled())return VirtualEntryResult.DISABLED
        val opened=if(qualityControl)VirtualEntryResult.QUALITY_CONTROL_OPENED else VirtualEntryResult.SHADOW_OPENED
        if(tx.shadowPosition(f.candidate.id)!=null)return opened
        val active=tx.shadowPositions()
        if(active.size>=24)return VirtualEntryResult.SHADOW_LIMIT
        // Control uses the same execution model and current risk profile, independently
        // of portfolio occupancy, daily P&L and the margin reserved by other positions.
        // Strategy-shadow retains the previous balance basis. Quality-control uses an
        // isolated reference budget (at least 1000 USDT and enough for configured margin).
        val a=tx.paperAccount()
        val policy=tx.riskPolicy()
        val reference=if(qualityControl)maxOf(1000.0,policy.maxNotional*(1.0+policy.leverage*0.01))else a.balance
        if(!reference.isFinite()||reference<=0)return VirtualEntryResult.INSUFFICIENT_BALANCE
        val isolated=object:RiskTransaction by tx{
            override fun paperPosition(id:String)=tx.shadowPosition(id)
            override fun savePaperPosition(p:PaperPosition)=tx.saveShadowPosition(p)
            override fun paperAccount()=a.copy(balance=reference,reserved=0.0,open=0,uncertain=0,closed=0,fees=0.0)
            override fun paperEnabled()=qualityControl||tx.paperEnabled()
            override fun reservedOpenRisk()=0.0
            override fun paperAssetBusy(asset:String)=false
            override fun closedNetSince(time:Long)=0.0
        }
        val result=paper.openFromBook(isolated,f.copy(stored=f.stored.copy(route=OutcomeMode.WORKING)),book,now,rules,retry)
        return if(result==VirtualEntryResult.OPENED)opened else result
    }
}
