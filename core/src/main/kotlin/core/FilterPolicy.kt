package core

/** Settings affect new decisions; previously published forecasts retain their route. */
data class FilterPolicy(val config: FilterConfig = FilterConfig(), val enabled: Boolean = true)
data class FilterControl(val resetCount: Int = 0, val disabled: Boolean = false) {
    init { require(resetCount >= 0) }
}
data class FilterRow(val key: SignalKey, val state: GateState, val control: FilterControl, val policy: FilterPolicy, val total: Int) {
    val route get() = if (control.disabled || (policy.enabled && state.gate == Gate.BLOCKED)) OutcomeMode.SHADOW else OutcomeMode.WORKING
}
/** Separate persistent controls; outcomes are never deleted. */
interface FilterPolicyTransaction : LedgerTransaction {
    fun filterPolicy(): FilterPolicy
    fun saveFilterPolicy(value: FilterPolicy)
    fun filterControl(key: SignalKey): FilterControl
    fun saveFilterControl(key: SignalKey, value: FilterControl)
    fun filterKeys(): List<SignalKey>
}
class FilterManager(private val ledger: ForecastLedger) {
    private fun LedgerTransaction.controls() = this as FilterPolicyTransaction
    fun policy() = ledger.transaction { controls().filterPolicy() }
    fun configure(value: FilterPolicy) = ledger.transaction { controls().saveFilterPolicy(value) }
    fun rows() = ledger.transaction {
        val tx=controls(); val policy=tx.filterPolicy()
        tx.filterKeys().map { key ->
            val all=gateOutcomes(key); val control=tx.filterControl(key)
            FilterRow(key, replayGate(all.drop(control.resetCount),SignalFilter(policy.config)),control,policy,all.size)
        }
    }
    fun disable(key: SignalKey, value: Boolean) = ledger.transaction {
        val tx=controls(); tx.saveFilterControl(key,tx.filterControl(key).copy(disabled=value))
    }
    fun reset(key: SignalKey) = ledger.transaction {
        val tx=controls(); tx.saveFilterControl(key,tx.filterControl(key).copy(resetCount=gateOutcomes(key).size))
    }
}
internal fun replayGate(outcomes: List<Outcome>, filter: SignalFilter) = outcomes.fold(GateState()) { state, result ->
    filter.record(state,result).copy(processedIds=emptySet())
}
