package core

/** No exchange execution exists in this version. */
enum class TradingMode { VIRTUAL, DEMO, LIVE }
object ModePolicy {
    fun available(mode: TradingMode) = mode == TradingMode.VIRTUAL
}
data class StoredForecast(val candidate: Candidate, val route: OutcomeMode)
data class LedgerSummary(val working: Int, val shadow: Int, val completed: Int)

/** Each call is atomic. Outcome IDs are unique forecast IDs; the journal is append-only. */
interface LedgerTransaction {
    fun forecast(id: String): StoredForecast?
    fun insertForecast(value: StoredForecast)
    fun outcome(id: String): Outcome?
    fun insertOutcome(key: SignalKey, value: Outcome)
    fun outcomes(key: SignalKey): List<Outcome>
    fun summary(): LedgerSummary
}
interface ForecastLedger { fun <T> transaction(block: LedgerTransaction.() -> T): T }

/** Future feed and settlement adapters use this single transactional boundary.
 * No automatic trade execution, no synthetic outcomes, no changing formulas.
 */
class ForecastCoordinator(private val ledger: ForecastLedger, private val filter: SignalFilter = SignalFilter()) {
    private fun LedgerTransaction.currentFilter(): SignalFilter = (this as? FilterPolicyTransaction)?.filterPolicy()?.let { SignalFilter(it.config) } ?: filter
    internal fun LedgerTransaction.restore(key: SignalKey): GateState = replayGate(outcomes(key).drop((this as? FilterPolicyTransaction)?.filterControl(key)?.resetCount ?: 0), currentFilter())
    fun state(key: SignalKey): GateState = ledger.transaction { restore(key) }
    fun register(candidate: Candidate): StoredForecast = ledger.transaction { registerIn(this, candidate) }
    internal fun registerIn(tx: LedgerTransaction, candidate: Candidate,applyFilter:Boolean=true): StoredForecast = with(tx) {
        forecast(candidate.id)?.let { require(it.candidate == candidate) { "Conflicting forecast ID" }; return@with it }
        val controls = this as? FilterPolicyTransaction
        val route = when {
            !applyFilter -> OutcomeMode.WORKING
            controls?.filterControl(candidate.key)?.disabled == true -> OutcomeMode.SHADOW
            controls?.filterPolicy()?.enabled == false -> OutcomeMode.WORKING
            else -> currentFilter().route(restore(candidate.key))
        }
        StoredForecast(candidate, route).also { insertForecast(it) }
    }
    fun settle(id: String, time: Long, netR: Double): GateState = ledger.transaction { settleIn(this,id,time,netR) }
    internal fun settleIn(tx: LedgerTransaction,id: String,time: Long,netR: Double): GateState = with(tx) {
        val stored = requireNotNull(forecast(id)) { "Unknown forecast" }
        require(time >= stored.candidate.time) { "Settlement precedes forecast" }
        val result = Outcome(id, time, netR, stored.route)
        val state = restore(stored.candidate.key)
        outcome(id)?.let { require(it == result) { "Conflicting duplicate settlement" }; return@with state }
        val updated = currentFilter().record(state, result)
        insertOutcome(stored.candidate.key, result)
        updated.copy(processedIds = emptySet())
    }
    fun summary(): LedgerSummary = ledger.transaction { summary() }
}
