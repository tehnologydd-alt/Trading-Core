package mobile.trading
import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONObject

/** Independent read-only queue; one durable result per account and forecast. */
internal class DemoSettlementWorker(private val context:Context){
    private val vault=DemoVault(context)
    private val store=DemoAutoStore(context)
    suspend fun run(){
        while(currentCoroutineContext().isActive){
            try{reconcileOne()}catch(e:CancellationException){throw e}catch(_:Exception){}
            delay(60_000)
        }
    }
    private suspend fun reconcileOne(){
        if(!vault.exists())return
        val account=withContext(Dispatchers.IO){val (api,key)=vault.read();try{demoFingerprint(api)}finally{key.fill(0)}}
        val candidate=withContext(Dispatchers.IO){
            DemoExecutionArchive(context).use{archive->
                val results=archive.settlements(account)
                val cycles=(archive.allCycles()+store.states()).associateBy{it.getString("signal")}.values
                cycles.filter{it.getString("account")==account&&it.optString("phase")=="DONE"&&it.optString("filled").toBigDecimalOrNull()?.signum()==1}
                    .filter{results[it.getString("signal")]?.optString("status")!="VERIFIED"}
                    .minByOrNull{results[it.getString("signal")]?.optLong("checked",0)?:0}
            }
        }?:return
        val client=DemoHistoryClient(context)
        val result=try{client.settle(candidate)}
        catch(e:CancellationException){throw e}
        catch(e:Exception){JSONObject().put("status","PENDING").put("checked",System.currentTimeMillis()).put("symbol",candidate.optString("symbol")).put("reason",if(e is IllegalStateException)e.message?.take(180) else e.javaClass.simpleName)}
        finally{client.close()}
        withContext(Dispatchers.IO){
            DemoExecutionArchive(context).use{it.saveSettlement(account,candidate.getString("signal"),result)}
        }
    }
}
