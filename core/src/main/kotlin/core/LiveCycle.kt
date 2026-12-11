package core

import java.math.BigDecimal

/**
 * Deterministic single-position execution reducer. All mutations are proposed as commands,
 * never performed here. A caller MUST durably commit Decision.next before sending a command.
 * An uncertain write is resolved by lookup, not by sending the same command again.
 */
enum class LiveCyclePhase { READY, ENTRY_PENDING, NEED_STOP, STOP_PENDING, NEED_TARGET, TARGET_PENDING, MONITOR, REPLACE_PENDING, RETIRE_PENDING, EXIT_PENDING, CLEANUP, DONE, REVIEW }
enum class LiveCommandKind { ENTER, STOP, TARGET, REPLACEMENT, CANCEL_STOP, EXIT, CANCEL_OWNED, LOOKUP_ENTRY, LOOKUP_STOP, LOOKUP_TARGET, LOOKUP_EXIT, LOOKUP_CANCELLATION }
data class LiveCommand(val kind:LiveCommandKind,val id:String,val qty:BigDecimal?=null,val price:BigDecimal?=null)
data class LiveProtectionOrder(val clientId:String,val price:BigDecimal,val status:String,val closePosition:Boolean,val side:String,val symbol:String,val positionSide:String="BOTH")
data class LiveCycleEvidence(
    val now:Long,val position:BigDecimal?,val ownedOnly:Boolean,val entry:LiveOrderObservation?=null,
    val avgEntry:BigDecimal?=null,val stops:Map<String,LiveProtectionOrder> = emptyMap(),
    val targets:Map<String,LiveOrderObservation> = emptyMap(),val exit:LiveOrderObservation?=null,
    val quote:BigDecimal?=null,val quoteTime:Long?=null,val reachedStage:Int=0,
    val openOwned:Set<String>?=null,val overlappingStopsSupported:Boolean=false,
    val missingStops:Set<String> = emptySet(),val missingTargets:Set<String> = emptySet(),
    val positionAverage:BigDecimal?=null
)
data class LiveCycleState(
    val plan:LiveOrderPlan,val identity:String,val rules:VirtualSymbolRules,
    val phase:LiveCyclePhase=LiveCyclePhase.READY,val filled:BigDecimal=BigDecimal.ZERO,
    val average:BigDecimal?=null,val allocation:List<DemoTarget> = emptyList(),
    val targetIndex:Int=0,val activeStop:String?=null,val activePrice:BigDecimal?=null,
    val pendingStop:String?=null,val pendingPrice:BigDecimal?=null,val pendingStage:Int=0,
    val stage:Int=0,val flatSince:Long?=null,val message:String="",val retryCount:Int=0,val retryAfter:Long=0L
){
    init{require(LiveIntentIdentity.valid(identity)&&plan.quantity.signum()>0&&plan.targets.size in 1..3&&plan.targets.size==plan.quantities.size)}
    // Binance IDs have max 36 characters; 28 hex characters + prefix + suffix.
    fun child(suffix:String):String { require(suffix.matches(Regex("[a-z0-9]{1,3}")));return identity.take(31)+"-"+suffix }
    fun protectionSuffixes()=listOf("s0","s1","s2")+ (1..2).flatMap{stage->(1..ProtectionPolicy.MAX_RETRIES).map{"s"+stage+it}}
    val entryId get()=identity
    val opposite get()=if(plan.side=="BUY")"SELL" else "BUY"
}
data class LiveCycleDecision(val next:LiveCycleState,val command:LiveCommand?=null)
object LiveCycle{
    private val zero=BigDecimal.ZERO
    private fun hold(s:LiveCycleState,msg:String)=LiveCycleDecision(s.copy(message=msg))
    private fun change(s:LiveCycleState,phase:LiveCyclePhase,msg:String,cmd:LiveCommand?=null)=LiveCycleDecision(s.copy(phase=phase,message=msg),cmd)
    private fun validOrder(s:LiveCycleState,o:LiveOrderObservation,id:String,side:String,reduce:Boolean)=
        o.symbol==s.plan.symbol&&o.clientId==id&&o.side==side&&o.positionSide=="BOTH"&&o.reduceOnly==reduce
    private fun stopMatches(s:LiveCycleState,p:LiveProtectionOrder,id:String,price:BigDecimal)=
        p.clientId==id&&p.symbol==s.plan.symbol&&p.positionSide=="BOTH"&&p.side==s.opposite&&p.closePosition&&p.price.compareTo(price)==0
    private fun currentStop(s:LiveCycleState,e:LiveCycleEvidence):Boolean{
        val id=s.activeStop?:return false;val price=s.activePrice?:return false
        val p=e.stops[id]?:return false
        return stopMatches(s,p,id,price)&&p.status=="NEW"
    }
    private fun amount(s:LiveCycleState,e:LiveCycleEvidence):BigDecimal?{
        val a=e.position?:return null
        if(a.signum()!=0&&a.signum()!=if(s.plan.side=="BUY")1 else -1)return null
        return a.abs().takeIf{it<=s.filled}
    }
    private fun allocation(s:LiveCycleState,filled:BigDecimal,average:BigDecimal):List<DemoTarget>?{
        // Recompute on actual partial fill without increasing quantity; keep the nearest feasible goals.
        val prices=s.plan.targets
        val step=s.rules.lotStep
        if(filled.remainder(step).signum()!=0)return null
        if(s.plan.priorityTargets)return PriorityTargets.allocate(filled,average,prices,s.plan.fee,s.plan.side=="BUY",step,s.rules.minQty,s.rules.minNotional,stop=s.plan.stop,minNetRR=s.plan.minNetRR,coverInitialRisk=s.plan.coverInitialRisk)?.takeIf{parts->parts.all{it.qty<=s.rules.maxQty}}
        val units=filled.divide(step,0,java.math.RoundingMode.DOWN)
        for(n in prices.size downTo 1){
            val need=prices.take(n).map{maxOf(s.rules.minQty.divide(step,0,java.math.RoundingMode.CEILING),s.rules.minNotional.divide(it*step,0,java.math.RoundingMode.CEILING))}
            val extra=units-need.fold(zero,BigDecimal::add)
            if(extra.signum()<0)continue
            val count=BigDecimal(n)
            val share=extra.divide(count,0,java.math.RoundingMode.DOWN)
            val rem=extra-share*count
            val parts=need.mapIndexed{i,v->DemoTarget(prices[i],(v+share+if(BigDecimal(i)<rem)BigDecimal.ONE else zero)*step)}
            if(parts.any{it.qty>s.rules.maxQty}||parts.fold(zero){a,t->a+t.qty}.compareTo(filled)!=0)continue
            if(parts.any{if(s.plan.side=="BUY")it.price<=average else it.price>=average})continue
            return parts
        }
        return null
    }
    private fun emergency(s:LiveCycleState,qty:BigDecimal):LiveCycleDecision=
        change(s,LiveCyclePhase.EXIT_PENDING,"Защита не подтверждена; требуется сокращение остатка",LiveCommand(LiveCommandKind.EXIT,s.child("x"),qty))
    private fun flat(s:LiveCycleState,e:LiveCycleEvidence):LiveCycleDecision {
        val at=s.flatSince
        if(at==null||e.now<at)return change(s.copy(flatSince=e.now),LiveCyclePhase.CLEANUP,"Ожидается повторная проверка нулевой позиции")
        if(e.now-at<5000||e.openOwned==null)return hold(s,"Ожидается подтверждение закрытия")
        if(e.openOwned.isNotEmpty())return LiveCycleDecision(s.copy(message="Сверка и отмена только собственных ордеров"),LiveCommand(LiveCommandKind.CANCEL_OWNED,s.identity))
        return change(s,LiveCyclePhase.DONE,"Позиция отсутствует, собственные ордера отсутствуют")
    }
    fun decide(s:LiveCycleState,e:LiveCycleEvidence,allowEntry:Boolean=false):LiveCycleDecision{
        if(s.phase==LiveCyclePhase.DONE)return LiveCycleDecision(s)
        if(s.phase==LiveCyclePhase.REVIEW){
            if(e.ownedOnly&&e.position?.signum()==0&&e.openOwned!=null)return flat(s,e)
            return hold(s,"Требуется ручная сверка позиции")
        }
        if(!e.ownedOnly)return hold(s,"Сторонняя позиция или ордер; автоматические изменения заблокированы")
        if(s.phase==LiveCyclePhase.READY){
            if(!allowEntry||e.position?.signum()!=0||e.openOwned?.isNotEmpty()!=false)return hold(s,"Вход не разрешён или счёт не пуст")
            return change(s,LiveCyclePhase.ENTRY_PENDING,"Намерение записано до отправки",LiveCommand(LiveCommandKind.ENTER,s.entryId,s.plan.quantity,s.plan.entry))
        }
        if(s.phase==LiveCyclePhase.ENTRY_PENDING){
            val o=e.entry?:return LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_ENTRY,s.entryId))
            if(!validOrder(s,o,s.entryId,s.plan.side,false)||o.type!="LIMIT"||o.quantity.compareTo(s.plan.quantity)!=0)return change(s,LiveCyclePhase.REVIEW,"Ответ входа не соответствует намерению")
            if(!o.terminal)return LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_ENTRY,s.entryId))
            if(o.executed.signum()==0){
                if(e.position?.signum()==0&&e.openOwned?.isEmpty()==true)return change(s,LiveCyclePhase.DONE,"IOC без исполнения")
                return hold(s,"Нулевое исполнение; требуется сверка счёта")
            }
            val avg=e.avgEntry?.takeIf{it.signum()>0}?:return hold(s,"Нет фактической средней цены входа")
            return change(s.copy(filled=o.executed,average=avg,allocation=allocation(s,o.executed,avg).orEmpty()),LiveCyclePhase.NEED_STOP,"Вход подтверждён; требуется SL")
        }
        val qty=amount(s,e)?:return hold(s,"Нет подтверждённого остатка или изменён объём позиции")
        if(qty.signum()>0&&e.positionAverage!=null&&s.average?.compareTo(e.positionAverage)!=0)
            return hold(s,"Фактическая средняя цена позиции отличается от сохранённого входа; требуется сверка")
        // A terminal IOC fill with an initially empty position snapshot must not become a false close.
        if(qty.signum()==0){
            if(s.phase==LiveCyclePhase.NEED_STOP&&s.flatSince==null)return hold(s,"Ожидается подтверждение позиции после IOC")
            return flat(s,e)
        }
        if(s.phase==LiveCyclePhase.CLEANUP)return change(s.copy(flatSince=null),LiveCyclePhase.REVIEW,"Позиция появилась при очистке")
        return when(s.phase){
            LiveCyclePhase.NEED_STOP->change(s.copy(pendingStop=s.child("s0"),pendingPrice=s.plan.stop),LiveCyclePhase.STOP_PENDING,"Первичный SL",LiveCommand(LiveCommandKind.STOP,s.child("s0"),price=s.plan.stop))
            LiveCyclePhase.STOP_PENDING->{
                val id=checkNotNull(s.pendingStop);val price=checkNotNull(s.pendingPrice)
                val p=e.stops[id]?:return if(id in e.missingStops)emergency(s,qty)else LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_STOP,id))
                if(!stopMatches(s,p,id,price))return change(s,LiveCyclePhase.REVIEW,"SL не соответствует намерению")
                when(p.status){
                    "NEW"->change(s.copy(activeStop=id,activePrice=price,pendingStop=null,pendingPrice=null),LiveCyclePhase.NEED_TARGET,"Первичный SL подтверждён")
                    "REJECTED","CANCELED","EXPIRED"->emergency(s,qty)
                    else->hold(s,"Сверка срабатывания SL")
                }
            }
            LiveCyclePhase.NEED_TARGET->{
                if(!currentStop(s,e)){
                    val active=s.activeStop
                    if(active in e.missingStops||e.stops[active]?.status in setOf("REJECTED","CANCELED","EXPIRED","FINISHED"))return emergency(s,qty)
                    return hold(s,"TP заблокированы: нет свежего подтверждения SL")
                }
                if(s.allocation.isEmpty())return emergency(s,qty)
                if(s.targetIndex>=s.allocation.size)return change(s,LiveCyclePhase.MONITOR,"Цели выставлены")
                val t=s.allocation[s.targetIndex]
                if(t.qty>qty)return change(s,LiveCyclePhase.REVIEW,"Остаток меньше плановой цели; нужна сверка")
                change(s,LiveCyclePhase.TARGET_PENDING,"Намерение TP записано",LiveCommand(LiveCommandKind.TARGET,s.child("t"+s.targetIndex),t.qty,t.price))
            }
            LiveCyclePhase.TARGET_PENDING->{
                val id=s.child("t"+s.targetIndex)
                val o=e.targets[id]?:return if(id in e.missingTargets)emergency(s,qty)else LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_TARGET,id))
                if(!validOrder(s,o,id,s.opposite,true)||o.quantity.compareTo(s.allocation[s.targetIndex].qty)!=0)return change(s,LiveCyclePhase.REVIEW,"Ответ TP не соответствует намерению")
                if(o.status in setOf("NEW","PARTIALLY_FILLED","FILLED"))change(s.copy(targetIndex=s.targetIndex+1),LiveCyclePhase.NEED_TARGET,"Цель подтверждена")
                else emergency(s,qty)
            }
            LiveCyclePhase.MONITOR->{
                val active=checkNotNull(s.activeStop)
                val stop=e.stops[active]?:return if(active in e.missingStops)emergency(s,qty)else LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_STOP,active))
                if(!stopMatches(s,stop,active,checkNotNull(s.activePrice)))return change(s,LiveCyclePhase.REVIEW,"Защита изменена извне")
                if(stop.status!="NEW")return if(stop.status in setOf("REJECTED","EXPIRED","CANCELED"))emergency(s,qty)else hold(s,"Срабатывание SL: проверка фактического остатка")
                val known=(0 until s.targetIndex).map{i->
                    val id=s.child("t"+i)
                    val o=e.targets[id]?:return LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_TARGET,id))
                    if(!validOrder(s,o,id,s.opposite,true)||o.quantity.compareTo(s.allocation[i].qty)!=0)return change(s,LiveCyclePhase.REVIEW,"Цель изменена извне")
                    if(o.status !in setOf("NEW","PARTIALLY_FILLED","FILLED"))return emergency(s,qty)
                    o
                }
                val observedClosed=known.fold(zero){a,o->a+o.executed}
                if((s.filled-observedClosed).compareTo(qty)!=0)return hold(s,"Остаток и исполнения целей не совпадают")
                val reached=ProtectionPolicy.confirmedStage(known.mapIndexed{i,o->o.status=="FILLED"&&o.executed.compareTo(s.allocation[i].qty)==0})
                if(reached<=s.stage)return hold(s,"SL и цели подтверждены")
                val retry=reached==s.pendingStage
                if(reached<s.pendingStage||retry&&(s.retryAfter<=0||e.now<s.retryAfter||s.retryCount>=ProtectionPolicy.MAX_RETRIES))return hold(s,"Перенос ожидает повторной сверки или исчерпан лимит; старый SL сохранён")
                val quote=e.quote?.takeIf{it.signum()>0}?:return hold(s,"Нет актуальной цены")
                if(e.quoteTime==null||e.now-e.quoteTime !in 0..2000L)return hold(s,"Цена устарела")
                val long=s.plan.side=="BUY"
                val desired=DemoAutoMath.trailingPrice(long,reached,checkNotNull(s.average),s.plan.fee,s.rules.tick,s.plan.targets.first())
                if(!DemoAutoMath.improves(long,desired,checkNotNull(s.activePrice)))return hold(s.copy(stage=reached),"Действующий SL не хуже")
                if(!s.rules.priceValid(desired)||!DemoAutoMath.placeable(long,quote,desired))return hold(s,"Новый SL недопустим; старый сохранён")
                if(!e.overlappingStopsSupported)return hold(s,"Без подтверждённой безопасной замены старый SL сохранён")
                val attempt=if(retry)s.retryCount+1 else 0
                val id=s.child("s"+reached+(if(attempt>0)attempt.toString() else ""))
                change(s.copy(pendingStop=id,pendingPrice=desired,pendingStage=reached,retryCount=attempt,retryAfter=0L),LiveCyclePhase.REPLACE_PENDING,"Проверка новой защиты до отмены прежней",LiveCommand(LiveCommandKind.REPLACEMENT,id,price=desired))
            }
            LiveCyclePhase.REPLACE_PENDING->{
                val id=checkNotNull(s.pendingStop);val price=checkNotNull(s.pendingPrice)
                val p=e.stops[id]
                if(p==null||p.status in setOf("REJECTED","CANCELED","EXPIRED")){
                    if(p==null)return hold(s,"Новый SL не найден; неоднозначный ответ, повторная отправка запрещена")
                    if(!currentStop(s,e))return hold(s,"Ни одна защита не подтверждена")
                    return change(s.copy(pendingStop=null,pendingPrice=null,retryAfter=e.now+ProtectionPolicy.RETRY_DELAY_MS),LiveCyclePhase.MONITOR,"Перенос отклонён; прежний SL сохранён, назначена ограниченная повторная сверка")
                }
                if(!stopMatches(s,p,id,price))return change(s,LiveCyclePhase.REVIEW,"Новая защита не соответствует запросу")
                if(p.status!="NEW")return hold(s,"Перенос не подтверждён; старый SL не отменяется")
                if(!currentStop(s,e))return change(s,LiveCyclePhase.REVIEW,"Прежняя защита изменилась при переносе")
                change(s,LiveCyclePhase.RETIRE_PENDING,"Новая защита подтверждена; отмена прежней",LiveCommand(LiveCommandKind.CANCEL_STOP,checkNotNull(s.activeStop)))
            }
            LiveCyclePhase.RETIRE_PENDING->{
                val id=checkNotNull(s.pendingStop);val p=e.stops[id]?:return LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_STOP,id))
                if(!stopMatches(s,p,id,checkNotNull(s.pendingPrice))||p.status!="NEW")return hold(s,"Новый SL требует сверки")
                val old=checkNotNull(s.activeStop)
                if(e.stops[old]?.status!="CANCELED")return LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_CANCELLATION,old))
                change(s.copy(activeStop=id,activePrice=s.pendingPrice,stage=s.pendingStage,pendingStop=null,pendingPrice=null,retryCount=0,retryAfter=0L),LiveCyclePhase.MONITOR,"Перенос SL подтверждён")
            }
            LiveCyclePhase.EXIT_PENDING->{
                val id=s.child("x");val o=e.exit?:return LiveCycleDecision(s,LiveCommand(LiveCommandKind.LOOKUP_EXIT,id))
                if(!validOrder(s,o,id,s.opposite,true))return change(s,LiveCyclePhase.REVIEW,"Защитный выход не соответствует намерению")
                if(o.terminal)change(s,LiveCyclePhase.REVIEW,"После защитного выхода осталась позиция")else hold(s,"Защитный выход ожидает подтверждения")
            }
            else->hold(s,"Состояние требует проверки")
        }
    }
}

/** A successful API response does not necessarily mean verified protection. */
enum class LiveReconciliationStatus { VERIFIED, PENDING, REVIEW }
data class LiveReconciliation(val status:LiveReconciliationStatus,val detail:String)
object LiveReconciliationCheck {
    fun assess(s:LiveCycleState,e:LiveCycleEvidence):LiveReconciliation{
        fun review(detail:String)=LiveReconciliation(LiveReconciliationStatus.REVIEW,detail)
        fun pending(detail:String)=LiveReconciliation(LiveReconciliationStatus.PENDING,detail)
        if(!e.ownedOnly||e.position==null)return review("Принадлежность позиции или ордеров не подтверждена")
        val qty=e.position.abs()
        if(s.phase==LiveCyclePhase.REVIEW)return review("Торговый цикл требует ручной сверки")
        if(qty.signum()==0)return if(s.phase==LiveCyclePhase.DONE&&e.openOwned?.isEmpty()==true)
            LiveReconciliation(LiveReconciliationStatus.VERIFIED,"Закрытие и отсутствие собственных ордеров подтверждены")
            else pending("Ожидается сверка нулевого остатка")
        if(s.phase==LiveCyclePhase.ENTRY_PENDING)return pending("Ожидается подтверждение фактического входа")
        if(e.position.signum()!=(if(s.plan.side=="BUY")1 else -1)||qty>s.filled)
            return review("Направление или объём позиции не совпадают с сохранённым циклом")
        if(e.positionAverage!=null&&s.average?.compareTo(e.positionAverage)!=0)
            return review("Средняя цена позиции изменилась извне")
        fun verifiedStop(id:String?,price:BigDecimal?):Boolean{
            if(id==null||price==null)return false
            val o=e.stops[id]?:return false
            return o.clientId==id&&o.symbol==s.plan.symbol&&o.positionSide=="BOTH"&&o.side==s.opposite&&o.closePosition&&o.status=="NEW"&&o.price.compareTo(price)==0&&e.openOwned?.contains(id)==true
        }
        if(!verifiedStop(s.activeStop,s.activePrice)){
            return if(s.phase in setOf(LiveCyclePhase.NEED_STOP,LiveCyclePhase.STOP_PENDING)&&s.activeStop==null)
                pending("Первичный SL ещё не подтверждён")
                else if(s.phase in setOf(LiveCyclePhase.REPLACE_PENDING,LiveCyclePhase.RETIRE_PENDING)&&verifiedStop(s.pendingStop,s.pendingPrice))
                    pending("Новый SL подтверждён; замена ещё не завершена")
                else review("Действующий SL не подтверждён")
        }
        if(s.phase!=LiveCyclePhase.MONITOR)return pending("SL подтверждён; ожидается завершение "+s.phase.name)
        if(s.targetIndex!=s.allocation.size||s.allocation.isEmpty())return review("Распределение целей не подтверждено")
        var closed=BigDecimal.ZERO
        for(i in s.allocation.indices){
            val id=s.child("t"+i)
            val o=e.targets[id]?:return review("Нет подтверждения TP"+(i+1))
            if(o.clientId!=id||o.symbol!=s.plan.symbol||o.positionSide!="BOTH"||o.side!=s.opposite||!o.reduceOnly||
                o.quantity.compareTo(s.allocation[i].qty)!=0||o.status !in setOf("NEW","PARTIALLY_FILLED","FILLED")||
                (o.status!="FILLED"&&e.openOwned?.contains(id)!=true))
                return review("Параметры или статус TP"+(i+1)+" не подтверждены")
            closed+=o.executed
        }
        if((s.filled-closed).compareTo(qty)!=0)return review("Остаток не совпадает с подтверждёнными исполнениями целей")
        return LiveReconciliation(LiveReconciliationStatus.VERIFIED,"Позиция, SL, TP и остаток подтверждены")
    }
}

/** Durable compare-and-set boundary. A revision can authorize at most one outbound command. */
data class LiveCycleRecord(val account:String,val mode:String,val revision:Long,val state:LiveCycleState){
    init{
        require(account.matches(Regex("[a-f0-9]{64}"))&&mode in setOf("MANUAL","AUTO")&&revision>=0)
        require(state.identity==LiveIntentIdentity.forSignal(account,state.plan.signal))
    }
}
interface LiveCyclePersistence{
    fun get(account:String,signal:String):LiveCycleRecord?
    fun commit(previous:LiveCycleRecord,next:LiveCycleState):Boolean
}
interface LiveCycleTransport{
    /** Return false if this command has no supported execution transport. */
    fun supports(command:LiveCommand):Boolean
    fun dispatch(record:LiveCycleRecord,command:LiveCommand)
}
enum class LiveDriverResult { IDLE, BLOCKED, CONFLICT, SAVED, DISPATCHED }
class LiveCycleDriver(private val store:LiveCyclePersistence,private val transport:LiveCycleTransport){
    fun step(record:LiveCycleRecord,evidence:LiveCycleEvidence,allowEntry:Boolean=false):LiveDriverResult{
        val decision=LiveCycle.decide(record.state,evidence,allowEntry)
        val command=decision.command
        if(command!=null&&!transport.supports(command))return LiveDriverResult.BLOCKED
        if(command==null&&decision.next==record.state)return LiveDriverResult.IDLE
        // LOOKUP commands never mutate exchange state. In the LIVE adapter their transport
        // is a no-op; the next iteration obtains fresh evidence. Do not grow the durable
        // journal on every poll of an unchanged pending state.
        if(command!=null&&command.kind in setOf(LiveCommandKind.LOOKUP_ENTRY,LiveCommandKind.LOOKUP_STOP,LiveCommandKind.LOOKUP_TARGET,LiveCommandKind.LOOKUP_EXIT,LiveCommandKind.LOOKUP_CANCELLATION)&&decision.next==record.state){
            return if(store.get(record.account,record.state.plan.signal)==record)LiveDriverResult.IDLE else LiveDriverResult.CONFLICT
        }
        if(!store.commit(record,decision.next))return LiveDriverResult.CONFLICT
        if(command==null)return LiveDriverResult.SAVED
        // Never catch and revert a committed pending state. On failure the next step reconciles.
        transport.dispatch(record.copy(revision=record.revision+1,state=decision.next),command)
        return LiveDriverResult.DISPATCHED
    }
}
