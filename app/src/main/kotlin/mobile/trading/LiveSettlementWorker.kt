package mobile.trading

import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.math.BigDecimal

/** Targeted read-only settlement, independent of the rolling account journal. */
internal class LiveSettlementWorker(private val context:Context){
    private val vault=DemoVault(context,AccountEnvironment.LIVE)
    suspend fun run(){
        while(currentCoroutineContext().isActive){
            try{reconcileOne()}catch(e:CancellationException){throw e}catch(_:Exception){}
            delay(60_000)
        }
    }
    private suspend fun reconcileOne(){
        if(!vault.exists()||FullBackup.blocked(context))return
        val account=withContext(Dispatchers.IO){
            val (api,key)=vault.read();try{demoFingerprint(api)}finally{key.fill(0)}
        }
        val candidate=withContext(Dispatchers.IO){LiveCycleDb(context).use{it.nextSettlement(account)}}?:return
        val client=DemoHistoryClient(context,AccountEnvironment.LIVE)
        val result=try{client.settleLive(candidate)}
        catch(e:CancellationException){throw e}
        catch(e:Exception){JSONObject().put("status","PENDING").put("checked",System.currentTimeMillis()).put("symbol",candidate.state.plan.symbol).put("reason",if(e is IllegalStateException)e.message?.take(180) else e.javaClass.simpleName)}
        finally{client.close()}
        withContext(Dispatchers.IO){
            LiveCycleDb(context).use{it.saveSettlement(candidate,result)}
            if(result.optString("status")=="VERIFIED")
                TradingAlerts.once(context,AlertGroup.LIVE,AlertType.RESULT,candidate.state.plan.symbol,"Подтверждённый чистый результат: "+result.optString("net")+" USDT",candidate.state.plan.signal,"live-settlement:"+candidate.state.identity)
        }
    }
}
@Composable internal fun LiveVerifiedResults(context:Context){
    var results by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var quality by remember{mutableStateOf<Map<Int,List<BigDecimal>>>(emptyMap())}
    LaunchedEffect(context){
        while(true){
            val loaded=withContext(Dispatchers.IO){
                try{
                    val (api,key)=DemoVault(context,AccountEnvironment.LIVE).read()
                    try{
                        val account=demoFingerprint(api)
                        val ledger=TradingRuntime.get(context).ledger
                        LiveCycleDb(context).use{db->
                            val groups=db.autoSettlements(account).mapNotNull{(id,r)->
                                val d=ledger.qualityDecision(id)?:return@mapNotNull null
                                val net=r.optString("net").toBigDecimalOrNull()?:return@mapNotNull null
                                d.liveMinimum to net
                            }.groupBy({it.first},{it.second})
                            db.settlements(account).values.toList() to groups
                        }
                    }finally{key.fill(0)}
                }catch(e:CancellationException){throw e}catch(_:Exception){emptyList<JSONObject>() to emptyMap<Int,List<BigDecimal>>()}
            }
            results=loaded.first;quality=loaded.second
            delay(5000)
        }
    }
    val verified=results.filter{it.optString("status")=="VERIFIED"}
    val nets=verified.map{it.getString("net").toBigDecimal()}
    val net=nets.fold(BigDecimal.ZERO){a,b->a+b}
    CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("LIVE · подтверждённые торговые циклы",style=MaterialTheme.typography.titleMedium)
        Text("Сверено "+verified.size+" · ожидают сверки "+results.count{it.optString("status")=="PENDING"},style=MaterialTheme.typography.bodySmall)
        if(verified.isNotEmpty()){
            Text("Чистый результат "+net.stripTrailingZeros().toPlainString()+" USDT",color=if(net.signum()>=0)Positive else Negative,style=MaterialTheme.typography.titleMedium)
            val wins=nets.count{it.signum()>0};val losses=nets.count{it.signum()<0}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                MetricTile("Win rate",java.lang.String.format(java.util.Locale.US,"%.1f",100.0*wins/nets.size)+"%",Modifier.weight(1f))
                MetricTile("Сверено",verified.size.toString(),Modifier.weight(1f))
            }
            ResultDistribution(wins,losses,nets.size-wins-losses)
            CumulativeNetChart(verified.sortedBy{it.optLong("closed")}.map{it.getString("net").toDouble()},"Сверенный накопленный P&L · LIVE")
        }
        Text("Только связанные полностью сверенные сделки, не весь счёт Binance.",style=MaterialTheme.typography.labelSmall)
        HorizontalDivider()
        Text("LIVE AUTO · результаты по порогу качества",style=MaterialTheme.typography.titleMedium)
        if(quality.isEmpty())Text("Нет новых сверенных автоматических сделок с сохранённым порогом.")
        quality.toSortedMap().forEach{(minimum,values)->
            val net=values.fold(BigDecimal.ZERO){a,b->a+b}
            Text((if(minimum==0)"Без фильтра" else "От "+minimum+"/100")+" · "+values.size+" сделок")
            Text("Win rate "+String.format(java.util.Locale.US,"%.1f",100.0*values.count{it.signum()>0}/values.size)+"% · P&L "+net.stripTrailingZeros().toPlainString()+" USDT",color=if(net.signum()>=0)Positive else Negative)
        }
        Text("Ручные сделки не включены в группы автофильтра.",style=MaterialTheme.typography.labelSmall)
        results.sortedByDescending{it.optLong("checked")}.take(10).forEach{r->
            HorizontalDivider()
            Text(r.optString("symbol")+" · "+if(r.optString("status")=="VERIFIED")r.optString("net")+" USDT" else "Сверка ожидается",style=MaterialTheme.typography.bodySmall)
            if(r.optString("status")!="VERIFIED")Text(r.optString("reason"),color=Amber,style=MaterialTheme.typography.labelSmall)
        }
    }}
}
