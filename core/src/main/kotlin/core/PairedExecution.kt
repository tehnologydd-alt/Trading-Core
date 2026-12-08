package core

data class ExecutionPair(val base:Candidate,val alt:Candidate,val variant:String,val budget:Double,
    val left:PaperPosition,val right:PaperPosition,val leftFills:List<VirtualFill>,val rightFills:List<VirtualFill>,val state:String="OPEN")
/** Two counterfactual positions; neither writes to the account or the signal filter. */
object PairedExecution{
    fun open(tx:RiskTransaction,f:TrackedForecast,alt:Candidate,book:BookSnapshot,now:Long,rules:VirtualSymbolRules,paper:PaperEngine):ExecutionPair?{
        val base=f.candidate
        if(!tx.paperEnabled()||f.status!=ForecastStatus.ACTIVE||alt.id!=base.id||alt.key!=base.key||alt.referencePrice!=base.referencePrice)return null
        val changedTp=alt.targets!=base.targets;val changedSl=alt.invalidation!=base.invalidation
        if(!changedTp&&!changedSl)return null
        if(changedTp&&!StructuralTargets.valid(base,alt.copy(invalidation=base.invalidation)))return null
        if(changedSl&&!StructuralStop.valid(base,alt.copy(targets=base.targets)))return null
        val account=tx.paperAccount();val policy=tx.riskPolicy()
        val budget=account.balance*policy.riskPercent/100
        if(!budget.isFinite()||budget<=0)return null
        val isolatedAccount=account.copy(reserved=0.0,open=0,uncertain=0,closed=0,fees=0.0)
        fun simulate(c:Candidate):PaperPosition?{
            var result:PaperPosition?=null
            val isolated=object:RiskTransaction by tx{
                override fun paperPosition(id:String)=result
                override fun savePaperPosition(p:PaperPosition){result=p}
                override fun paperAccount()=isolatedAccount
                override fun paperAssetBusy(asset:String)=false
                override fun closedNetSince(time:Long)=0.0
                override fun riskPolicy()=policy
            }
            val v=paper.openFromBook(isolated,f.copy(stored=StoredForecast(c,OutcomeMode.WORKING)),book,now,rules,true)
            return if(v==VirtualEntryResult.OPENED)result else null
        }
        val a=simulate(base)?:return null;val z=simulate(alt)?:return null
        if(a.entry!=z.entry||a.openedAt!=z.openedAt)return null
        fun initial(p:PaperPosition)=listOf(VirtualFill(p.openedAt,"ENTRY",p.quantity,p.entry,p.fees))
        val comparisonBudget=if(policy.sizing==PositionSizing.AMOUNT)a.quantity*(kotlin.math.abs(a.entry-base.invalidation)+a.feeRate*(a.entry+base.invalidation)) else budget
        return ExecutionPair(base,alt,if(changedTp&&changedSl)"TP+SL" else if(changedTp)"TP" else "SL",comparisonBudget,a,z,initial(a),initial(z))
    }
    fun advance(p:ExecutionPair,book:BookSnapshot,now:Long):ExecutionPair{
        if(p.state!="OPEN")return p
        if(now-p.left.openedAt>=2*60*60_000L)return p.copy(state="UNVERIFIED")
        val a=p.leftFills.toMutableList();val z=p.rightFills.toMutableList()
        val left=BookExecution.advance(p.left,p.base,book,now){a.add(it)}
        val right=BookExecution.advance(p.right,p.alt,book,now){z.add(it)}
        val state=if(left.status==PaperStatus.UNVERIFIED||right.status==PaperStatus.UNVERIFIED)"UNVERIFIED"
            else if(left.status==PaperStatus.CLOSED&&right.status==PaperStatus.CLOSED)"PENDING" else "OPEN"
        return p.copy(left=left,right=right,leftFills=a,rightFills=z,state=state)
    }
}
