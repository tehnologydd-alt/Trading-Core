package core
import java.math.BigDecimal
fun main(){
    fun d(v:String)=BigDecimal(v)
    val rules=VirtualSymbolRules(d("0.1"),d("0.1"),d("100000"),d("0.1"),d("0.1"),d("100"),d("0.1"),d("0.1"),d("100"),d("5"))
    val plan=LiveOrderPlan("book:cycle","BTCUSDT","BUY",d("100"),d("90"),listOf(d("1"),d("1"),d("1")),listOf(d("110"),d("120"),d("130")),1,d("0.0005"))
    val base=LiveCycleState(plan,LiveIntentIdentity.forSignal("a".repeat(64),plan.signal),rules)
    val empty=LiveCycleEvidence(1000,d("0"),true,openOwned=emptySet())
    check(LiveCycle.decide(base,empty).command==null)
    val start=LiveCycle.decide(base,empty,true)
    check(start.command?.kind==LiveCommandKind.ENTER&&start.next.phase==LiveCyclePhase.ENTRY_PENDING)
    check(LiveCycle.decide(start.next,empty,true).command?.kind==LiveCommandKind.LOOKUP_ENTRY)
    val entry=LiveOrderObservation(plan.symbol,"123",base.entryId,"BUY","BOTH","LIMIT",false,d("3"),d("2"),"EXPIRED",1000)
    val position=empty.copy(position=d("2"),entry=entry,avgEntry=d("99.5"))
    val accepted=LiveCycle.decide(start.next,position).next
    check(accepted.phase==LiveCyclePhase.NEED_STOP&&accepted.filled==d("2")&&accepted.allocation.fold(d("0")){a,t->a+t.qty}.compareTo(d("2"))==0)
    check(LiveCycle.decide(accepted,position.copy(position=d("0"))).next.phase==LiveCyclePhase.NEED_STOP)
    val initial=LiveCycle.decide(accepted,position)
    check(initial.command?.kind==LiveCommandKind.STOP)
    check(LiveCycle.decide(initial.next,position).command?.kind==LiveCommandKind.LOOKUP_STOP)
    val sid=initial.command!!.id
    val sl=LiveProtectionOrder(sid,d("90"),"NEW",true,"SELL","BTCUSDT")
    var evidence=position.copy(stops=mapOf(sid to sl))
    var state=LiveCycle.decide(initial.next,evidence).next
    check(state.phase==LiveCyclePhase.NEED_TARGET)
    check(LiveCycle.decide(state,position).command==null)
    repeat(state.allocation.size){i->
        val target=LiveCycle.decide(state,evidence)
        check(target.command?.kind==LiveCommandKind.TARGET)
        check(LiveCycle.decide(target.next,evidence).command?.kind==LiveCommandKind.LOOKUP_TARGET)
        val cmd=target.command!!
        val order=LiveOrderObservation(plan.symbol,(200+i).toString(),cmd.id,"SELL","BOTH","LIMIT",true,cmd.qty!!,d("0"),"NEW",1001)
        evidence=evidence.copy(targets=evidence.targets+(cmd.id to order))
        state=LiveCycle.decide(target.next,evidence).next
    }
    state=LiveCycle.decide(state,evidence).next
    check(state.phase==LiveCyclePhase.MONITOR)
    val verified=evidence.copy(openOwned=evidence.stops.keys+evidence.targets.keys,positionAverage=d("99.5"))
    check(LiveReconciliationCheck.assess(state,verified).status==LiveReconciliationStatus.VERIFIED)
    check(LiveReconciliationCheck.assess(state,verified.copy(ownedOnly=false)).status==LiveReconciliationStatus.REVIEW)
    check(LiveReconciliationCheck.assess(state,verified.copy(stops=emptyMap())).status==LiveReconciliationStatus.REVIEW)
    check(LiveReconciliationCheck.assess(state,verified.copy(targets=emptyMap())).status==LiveReconciliationStatus.REVIEW)
    check(LiveReconciliationCheck.assess(state,verified.copy(position=d("1"))).status==LiveReconciliationStatus.REVIEW)
    check(LiveReconciliationCheck.assess(state,verified.copy(positionAverage=d("101"))).status==LiveReconciliationStatus.REVIEW)
    check(LiveReconciliationCheck.assess(initial.next,position).status==LiveReconciliationStatus.PENDING)
    val changed=LiveCycle.decide(state,verified.copy(positionAverage=d("101")))
    check(changed.command==null&&changed.next.phase==state.phase)
    check(LiveCycle.decide(state,evidence.copy(ownedOnly=false)).command==null)
    val touched=evidence.copy(now=2000,quote=d("111"),quoteTime=2000,reachedStage=1)
    check(LiveCycle.decide(state,touched).command==null)
    check(LiveCycle.decide(state,touched.copy(overlappingStopsSupported=true)).command==null)
    val firstId=state.child("t0")
    val firstOrder=checkNotNull(evidence.targets[firstId])
    val partialQty=firstOrder.quantity.divide(d("2"))
    val partialEvidence=touched.copy(position=state.filled-partialQty,targets=evidence.targets+(firstId to firstOrder.copy(executed=partialQty,status="PARTIALLY_FILLED")),overlappingStopsSupported=true)
    check(LiveCycle.decide(state,partialEvidence).command==null)
    val executed=touched.copy(position=state.filled-firstOrder.quantity,targets=evidence.targets+(firstId to firstOrder.copy(executed=firstOrder.quantity,status="FILLED")))
    val replace=LiveCycle.decide(state,executed.copy(overlappingStopsSupported=true))
    check(replace.command?.kind==LiveCommandKind.REPLACEMENT&&replace.next.phase==LiveCyclePhase.REPLACE_PENDING)
    check(LiveCycle.decide(replace.next,executed).command==null)
    check(LiveCycle.decide(replace.next,executed.copy(missingStops=setOf(replace.command!!.id))).next.phase==LiveCyclePhase.REPLACE_PENDING)
    val cmd=replace.command!!
    val newStop=sl.copy(clientId=cmd.id,price=cmd.price!!)
    val both=executed.copy(stops=mapOf(sid to sl,cmd.id to newStop))
    val declined=LiveCycle.decide(replace.next,both.copy(stops=mapOf(sid to sl,cmd.id to newStop.copy(status="REJECTED")))).next
    check(declined.phase==LiveCyclePhase.MONITOR&&declined.activeStop==sid&&declined.retryAfter>both.now)
    check(LiveCycle.decide(declined,executed.copy(overlappingStopsSupported=true)).command==null)
    val retry=LiveCycle.decide(declined,executed.copy(now=declined.retryAfter,quoteTime=declined.retryAfter,overlappingStopsSupported=true))
    check(retry.command?.kind==LiveCommandKind.REPLACEMENT&&retry.command!!.id!=cmd.id&&retry.next.retryCount==1)
    check(ProtectionPolicy.confirmedStage(listOf(false,true,true))==0)
    check(ProtectionPolicy.confirmedStage(listOf(true,false,true))==1)
    check(ProtectionPolicy.confirmedStage(listOf(true,true,true))==2)
    val retire=LiveCycle.decide(replace.next,both)
    check(retire.command?.kind==LiveCommandKind.CANCEL_STOP&&retire.command.id==sid)
    check(LiveCycle.decide(retire.next,both).command?.kind==LiveCommandKind.LOOKUP_CANCELLATION)
    val moved=LiveCycle.decide(retire.next,both.copy(stops=mapOf(sid to sl.copy(status="CANCELED"),cmd.id to newStop))).next
    check(moved.stage==1&&moved.activeStop==cmd.id&&moved.phase==LiveCyclePhase.MONITOR)
    val flat=LiveCycle.decide(moved,both.copy(position=d("0"),now=3000,openOwned=emptySet())).next
    check(flat.phase==LiveCyclePhase.CLEANUP)
    check(LiveCycle.decide(flat,both.copy(position=d("0"),now=4000,openOwned=emptySet())).next.phase==LiveCyclePhase.CLEANUP)
    check(LiveCycle.decide(flat,both.copy(position=d("0"),now=9000,openOwned=emptySet())).next.phase==LiveCyclePhase.DONE)
    val rejected=LiveCycle.decide(initial.next,evidence.copy(stops=mapOf(sid to sl.copy(status="REJECTED"))))
    check(rejected.command?.kind==LiveCommandKind.EXIT)
    check(LiveCycle.decide(rejected.next,position).command?.kind==LiveCommandKind.LOOKUP_EXIT)
    val account="a".repeat(64)
    var record=LiveCycleRecord(account,"MANUAL",0,base)
    val storage=object:LiveCyclePersistence{
        override fun get(account:String,signal:String)=record.takeIf{it.account==account&&it.state.plan.signal==signal}
        override fun commit(previous:LiveCycleRecord,next:LiveCycleState):Boolean{
            if(previous!=record)return false
            record=previous.copy(revision=previous.revision+1,state=next)
            return true
        }
    }
    val calls=mutableListOf<LiveCommandKind>()
    val transport=object:LiveCycleTransport{
        override fun supports(command:LiveCommand)=true
        override fun dispatch(r:LiveCycleRecord,command:LiveCommand){
            check(r==record&&r.revision>0)
            calls.add(command.kind)
            if(command.kind==LiveCommandKind.ENTER)error("simulated network timeout after commit")
        }
    }
    val driver=LiveCycleDriver(storage,transport)
    val original=record
    check(runCatching{driver.step(original,empty,true)}.isFailure)
    check(record.state.phase==LiveCyclePhase.ENTRY_PENDING&&record.revision==1L)
    check(driver.step(original,empty,true)==LiveDriverResult.CONFLICT)
    val pendingRecord=record
    repeat(100){
        check(LiveCycleDriver(storage,transport).step(record,empty,true)==LiveDriverResult.IDLE)
    }
    check(record==pendingRecord)
    check(calls==listOf(LiveCommandKind.ENTER))
    val disabled=object:LiveCycleTransport{
        override fun supports(command:LiveCommand)=false
        override fun dispatch(record:LiveCycleRecord,command:LiveCommand)=error("unsupported")
    }
    val before=record
    check(LiveCycleDriver(storage,disabled).step(record,empty,true)==LiveDriverResult.BLOCKED&&record==before)
    println("PASS: LIVE cycle, durable CAS and restart after ambiguous send")
}
