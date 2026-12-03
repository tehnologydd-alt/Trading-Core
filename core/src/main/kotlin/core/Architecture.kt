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
    private fun LedgerTransaction.restore(key: SignalKey): GateState = outcomes(key).fold(GateState()) { state, outcome ->
        // Uniqueness is enforced in the durable journal; no unbounded in-memory ID set.
        filter.record(state, outcome).copy(processedIds = emptySet())
    }
    fun state(key: SignalKey): GateState = ledger.transaction { restore(key) }
    fun register(candidate: Candidate): StoredForecast = ledger.transaction {
        forecast(candidate.id)?.let { require(it.candidate == candidate) { "Conflicting forecast ID" }; return@transaction it }
        val route = filter.route(restore(candidate.key))
        StoredForecast(candidate, route).also { insertForecast(it) }
    }
    fun settle(id: String, time: Long, netR: Double): GateState = ledger.transaction {
        val stored = requireNotNull(forecast(id)) { "Unknown forecast" }
        require(time >= stored.candidate.time) { "Settlement precedes forecast" }
        val result = Outcome(id, time, netR, stored.route)
        val state = restore(stored.candidate.key)
        outcome(id)?.let { require(it == result) { "Conflicting duplicate settlement" }; return@transaction state }
        val updated = filter.record(state, result)
        insertOutcome(stored.candidate.key, result)
        updated.copy(processedIds = emptySet())
    }
    fun summary(): LedgerSummary = ledger.transaction { summary() }
}
