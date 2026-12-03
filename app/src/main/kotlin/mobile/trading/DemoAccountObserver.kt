package mobile.trading

import android.content.Context
import core.AccountEnvironment
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

internal data class DemoObserved(val snapshot:DemoSnapshot?=null,val account:String="",val error:String?=null)
internal class DemoAccountObserver(private val context:Context){
    private val vault=DemoVault(context,AccountEnvironment.DEMO)
    private val client=DemoClient(AccountEnvironment.DEMO)
    private val mutable=MutableStateFlow(DemoObserved())
    val state=mutable.asStateFlow()
    suspend fun run(){
        while(currentCoroutineContext().isActive){
            try{
                if(!vault.exists())mutable.value=DemoObserved()
                else{
                    val (api,key)=withContext(Dispatchers.IO){vault.read()}
                    try{
                        val account=demoFingerprint(api)
                        if(mutable.value.account!=account)mutable.value=DemoObserved(account=account)
                        val s=client.snapshot(api,key)
                        mutable.value=DemoObserved(s,account)
                    }finally{key.fill(0)}
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){mutable.value=mutable.value.copy(error=if(e is IllegalStateException)e.message else e.javaClass.simpleName)}
            delay(10_000)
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
