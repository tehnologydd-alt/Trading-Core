package mobile.trading

import android.content.Context
import core.AccountEnvironment
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.channels.Channel
import java.security.MessageDigest

internal data class DemoObserved(val snapshot:DemoSnapshot?=null,val account:String="",val error:String?=null)
internal class DemoAccountObserver(private val context:Context,private val env:AccountEnvironment=AccountEnvironment.DEMO){
    private val vault=DemoVault(context,env)
    private val client=DemoClient(env)
    private val mutable=MutableStateFlow(DemoObserved())
    val state=mutable.asStateFlow()
    private val refresh=Channel<Unit>(Channel.CONFLATED)
    private val executionWake=Channel<Unit>(Channel.CONFLATED)
    val orderCache=PrivateOrderCache()
    private val privateStream=DemoPrivateStream(vault,env,orderCache){refresh.trySend(Unit);if(env==AccountEnvironment.DEMO)executionWake.trySend(Unit)}
    suspend fun awaitExecution(){withTimeoutOrNull(4000){executionWake.receive()}}
    val privateStatus=privateStream.status
    val book=ExchangeBookStream(env)
    suspend fun run()=coroutineScope{
        launch{privateStream.run()}
        launch{state.map{it.snapshot?.positions.orEmpty().map{p->p.symbol}.distinct().sorted().take(20).toSet()}.distinctUntilChanged().collectLatest{book.run(it)}}
        try{poll()}finally{mutable.value=DemoObserved()}
    }
    private suspend fun poll(){
        var retry=10_000L
        while(currentCoroutineContext().isActive){
            try{
                if(!vault.exists()){mutable.value=DemoObserved();retry=10_000L}
                else{
                    val (api,key)=withContext(Dispatchers.IO){vault.read()}
                    try{
                        val account=demoFingerprint(api)
                        if(mutable.value.account!=account)mutable.value=DemoObserved(account=account)
                        val s=client.snapshot(api,key)
                        mutable.value=DemoObserved(s,account)
                        retry=10_000L
                    }finally{key.fill(0)}
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){mutable.value=mutable.value.copy(error=if(e is IllegalStateException)e.message else e.javaClass.simpleName);retry=(retry*2).coerceAtMost(60_000)}
            // Coalesced events wake reconciliation; minimum interval avoids request storms.
            delay(1000)
            if(retry==10_000L)withTimeoutOrNull(retry-1000){refresh.receive()}else delay(retry-1000)
        }
    }
}
internal fun demoFingerprint(api:String)=MessageDigest.getInstance("SHA-256").digest(api.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}

/** Ownership is established by persisted cycle/account plus an exact exchange client order ID.
 * A position on the same symbol alone never proves ownership. */
internal fun observedOwner(p:DemoPosition,snapshot:DemoSnapshot,cycles:List<org.json.JSONObject>,account:String):org.json.JSONObject?{
    val sign=if(p.side=="LONG")"BUY" else "SELL"
    val matches=cycles.filter{s->
        s.optString("phase")!="DONE"&&s.optString("account")==account&&s.optString("symbol")==p.symbol&&s.optString("side")==sign&&p.positionSide=="BOTH"&&
        s.optString("filled").toBigDecimalOrNull()?.let{it>=p.amount.toBigDecimal().abs()}==true
    }
    val s=matches.singleOrNull()?:return null
    val base=s.optString("base")
    if(base.isBlank())return null
    val ids=setOf(base+"-s",base+"-b",base+"-c",base+"-r1",base+"-r2",base+"-f1",base+"-f2",base+"-t0",base+"-t1",base+"-t2")
    return s.takeIf{(snapshot.orders+snapshot.conditionalOrders.orEmpty()).any{o->o.symbol==p.symbol&&o.clientId in ids}}
}
