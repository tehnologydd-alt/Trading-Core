package core

enum class Gate { ACTIVE, WATCH, BLOCKED }
enum class GateReason { NONE, LOSS_STREAK, FOUR_OF_FIVE, RECOVERED }
enum class OutcomeMode { WORKING, SHADOW }
data class FilterConfig(val watchLosses: Int=2, val blockLosses: Int=3, val minBlockMs: Long=86_400_000, val restoreWins: Int=3, val autoRestore: Boolean=true) {
    init { require(watchLosses in 1 until blockLosses && minBlockMs>=0 && restoreWins>=2) }
}
// Net R includes execution costs. A zero result breaks both streaks.
data class Outcome(val id: String, val time: Long, val netR: Double, val mode: OutcomeMode) {
    init { require(id.isNotBlank() && time>0 && netR.isFinite()) }
}
data class GateState(val gate: Gate=Gate.ACTIVE, val blockedAt: Long?=null, val working: List<Outcome> = emptyList(), val shadow: List<Outcome> = emptyList(), val processedIds: Set<String> = emptySet(), val lastTime: Long=0, val reason: GateReason=GateReason.NONE)
class SignalFilter(private val config: FilterConfig=FilterConfig()) {
    fun route(state: GateState): OutcomeMode = if(state.gate==Gate.BLOCKED) OutcomeMode.SHADOW else OutcomeMode.WORKING
    fun record(state: GateState, result: Outcome): GateState {
        if(result.id in state.processedIds) return state
        require(result.time>=state.lastTime) { "Outcomes must arrive in chronological order" }
        val base=state.copy(processedIds=state.processedIds+result.id,lastTime=result.time)
        if(state.gate==Gate.BLOCKED) {
            if(result.mode!=OutcomeMode.SHADOW) return base // old open working positions never unblock a gate
            val shadow=(state.shadow+result).takeLast(maxOf(5,config.restoreWins))
            val updated=base.copy(shadow=shadow)
            return if(config.autoRestore && result.time-checkNotNull(state.blockedAt)>=config.minBlockMs && shadow.takeLast(config.restoreWins).size==config.restoreWins && shadow.takeLast(config.restoreWins).all { it.netR>0 } && shadow.sumOf { it.netR }>0) updated.copy(gate=Gate.ACTIVE,blockedAt=null,working=emptyList(),shadow=emptyList(),reason=GateReason.RECOVERED) else updated
        }
        if(result.mode!=OutcomeMode.WORKING) return base
        val w=(state.working+result).takeLast(maxOf(5,config.blockLosses,config.watchLosses))
        val streak=w.asReversed().takeWhile { it.netR<0 }.size
        val last5=w.takeLast(5)
        val block=streak>=config.blockLosses || (last5.size==5 && last5.count { it.netR<0 }>=4 && last5.sumOf { it.netR }<0)
        return base.copy(working=w,gate=if(block) Gate.BLOCKED else if(streak>=config.watchLosses) Gate.WATCH else Gate.ACTIVE,blockedAt=if(block) result.time else null,shadow=emptyList(),reason=when { streak>=config.blockLosses -> GateReason.LOSS_STREAK; block -> GateReason.FOUR_OF_FIVE; streak>=config.watchLosses -> GateReason.LOSS_STREAK; else -> GateReason.NONE })
    }
    fun manualReset(state: GateState): GateState = state.copy(gate=Gate.ACTIVE,blockedAt=null,working=emptyList(),shadow=emptyList(),reason=GateReason.NONE)
}
// Per-key state. Persist state and outcome IDs atomically in the Android integration.
class FilterBook(private val filter: SignalFilter=SignalFilter()) {
    private val states=mutableMapOf<SignalKey,GateState>()
    fun state(key: SignalKey)=states[key]?:GateState()
    fun route(key: SignalKey)=filter.route(state(key))
    fun record(key: SignalKey,result: Outcome): GateState = filter.record(state(key),result).also { states[key]=it }
    fun reset(key: SignalKey) { states[key]=filter.manualReset(state(key)) }
}
