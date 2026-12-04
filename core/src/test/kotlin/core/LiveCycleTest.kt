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
    check(LiveCycle.decide(state,evidence.copy(ownedOnly=false)).command==null)
    val touched=evidence.copy(now=2000,quote=d("111"),quoteTime=2000,reachedStage=1)
    check(LiveCycle.decide(state,touched).command==null)
    val replace=LiveCycle.decide(state,touched.copy(overlappingStopsSupported=true))
    check(replace.command?.kind==LiveCommandKind.REPLACEMENT&&replace.next.phase==LiveCyclePhase.REPLACE_PENDING)
    check(LiveCycle.decide(replace.next,touched).command?.kind==LiveCommandKind.LOOKUP_STOP)
    val cmd=replace.command!!
    val newStop=sl.copy(clientId=cmd.id,price=cmd.price!!)
    val both=touched.copy(stops=mapOf(sid to sl,cmd.id to newStop))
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
    println("PASS: LIVE cycle reservation, partial IOC, stop before targets, replacement and confirmed closure")
}
