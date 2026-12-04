package core

/** Selection policy, shared by manual and automatic validation. No market mutation. */
object LiveEntryQueuePolicy{
    fun eligible(f:TrackedForecast,now:Long,armedAt:Long?=null):Boolean{
        val entered=f.enteredAt?:return false
        return BookExecution.usesBook(f.candidate.id)&&AccountEnvironment.forForecast(f.candidate.id)==AccountEnvironment.LIVE&&
            f.status==ForecastStatus.ACTIVE&&f.stored.route==OutcomeMode.WORKING&&f.hits==0&&
            now-entered in 0L..30_000L&&(armedAt==null||entered>armedAt)
    }
}
enum class LiveQueueState { RESERVED, TEST_ACCEPTED, TEST_UNCONFIRMED }
object LiveQueueTransition{
    fun allowed(from:LiveQueueState,to:LiveQueueState)=from==LiveQueueState.RESERVED&&to!=LiveQueueState.RESERVED
}
