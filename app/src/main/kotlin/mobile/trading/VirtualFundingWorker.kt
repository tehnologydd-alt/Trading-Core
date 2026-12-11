package mobile.trading

import core.*
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Public production market data only. No keys, no order requests. */
internal class VirtualFundingWorker(private val ledger:SqlLedger){
    private val client=OkHttpClient.Builder().callTimeout(15,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private fun get(path:String):String=client.newCall(Request.Builder().url(AccountEnvironment.LIVE.host+path).get().build()).execute().use{r->
        check(r.isSuccessful){"Funding HTTP "+r.code}
        checkNotNull(r.body).string()
    }
    private fun rates(job:VirtualFundingJob):List<FundingRateRow>{
        val p=job.position
        require(p.asset.matches(Regex("[A-Z0-9]{1,20}USDT")))
        val end=checkNotNull(p.endedAt)
        val server=JSONObject(get("/fapi/v1/time")).getLong("serverTime")
        check(server-end>=300_000L){"Ожидание 5 минут после закрытия"}
        val from=(p.openedAt-VirtualFundingMath.BOUNDARY_MS).coerceAtLeast(1)
        val to=end+VirtualFundingMath.BOUNDARY_MS
        val rows=JSONArray(get("/fapi/v1/fundingRate?symbol="+p.asset+"&startTime="+from+"&endTime="+to+"&limit=1000"))
        check(rows.length()<1000){"Funding: предел истории API; итог не подтверждён"}
        return (0 until rows.length()).map{i->
            val j=rows.getJSONObject(i)
            check(j.getString("symbol")==p.asset)
            FundingRateRow(j.getLong("fundingTime"),j.getString("fundingRate").toDouble(),j.getString("markPrice").toDouble())
        }.sortedBy{it.time}
    }
    suspend fun run(){
        while(currentCoroutineContext().isActive){
            try{
                withContext(Dispatchers.IO){
                    val job=ledger.nextFundingJob(System.currentTimeMillis())
                    if(job!=null)try{
                        val rows=rates(job)
                        ledger.settleFunding(job,rows,System.currentTimeMillis())
                    }catch(e:CancellationException){throw e}catch(e:Exception){
                        ledger.fundingFailure(job,System.currentTimeMillis(),e.message?.take(200)?:"Funding недоступен",e is UnverifiedFundingException)
                    }
                    val pair=ledger.pendingPair(System.currentTimeMillis())?:return@withContext
                    try{ledger.settlePair(pair,rates(pair.left),rates(pair.right),System.currentTimeMillis())}
                    catch(e:CancellationException){throw e}catch(e:Exception){ledger.pairFailure(pair,System.currentTimeMillis(),e.message?:"Funding пары недоступен",e is UnverifiedFundingException)}
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){}
            delay(15_000)
        }
    }
}
