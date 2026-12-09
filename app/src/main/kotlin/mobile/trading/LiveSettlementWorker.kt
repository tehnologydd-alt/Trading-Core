package mobile.trading

import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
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
@Composable internal fun LiveVerifiedResults(context:Context,historyRefresh:Int=0){
    var results by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var quality by remember{mutableStateOf<Map<Int,List<BigDecimal>>>(emptyMap())}
    LaunchedEffect(context,historyRefresh){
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
    CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("LIVE · сверенные торговые циклы",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
        Text(if(nets.isEmpty())"—" else signedStat(net.toDouble())+" USDT",style=MaterialTheme.typography.headlineMedium,color=statTint(net.toDouble()))
        val wins=nets.count{it.signum()>0};val losses=nets.count{it.signum()<0}
        val gain=nets.filter{it.signum()>0}.sumOf{it};val loss=nets.filter{it.signum()<0}.sumOf{it}.abs()
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            StatValue("Сверено",verified.size.toString(),Modifier.weight(1f))
            StatValue("Win rate",if(nets.isEmpty())"—" else String.format(java.util.Locale.US,"%.1f%%",100.0*wins/nets.size),Modifier.weight(1f))
            StatValue("Profit factor",if(loss.signum()==0)"—" else String.format(java.util.Locale.US,"%.2f",gain.divide(loss,6,java.math.RoundingMode.HALF_UP).toDouble()),Modifier.weight(1f))
        }
        Text("Ожидают сверки "+results.count{it.optString("status")=="PENDING"},style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(nets.isNotEmpty()){
            ResultDistribution(wins,losses,nets.size-wins-losses)
            ReportCurve(verified.map{it.optLong("closed") to it.getString("net").toDouble()},"Сверенный накопленный P&L · LIVE",statTint(net.toDouble()))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf("P&L" to "pnl","Комиссии" to "fees","Funding" to "funding").forEach{(label,k)->
                    val parts=verified.map{it.optString(k).toBigDecimalOrNull()}
                    val total=if(parts.any{it==null})null else parts.filterNotNull().sumOf{it}
                    StatValue(label,total?.let{signedStat(it.toDouble())}?:"—",Modifier.weight(1f),total?.let{statTint(it.toDouble())}?:MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text("Только связанные полностью сверенные сделки, не весь счёт Binance.",style=MaterialTheme.typography.labelSmall)
    }}
    TradeVisualCard("Автоторговля по порогам"){
        if(quality.isEmpty())Text("Нет новых сверенных автоматических сделок с сохранённым порогом.",style=MaterialTheme.typography.bodySmall)
        val scale=quality.values.maxOfOrNull{v->v.sumOf{it}.abs().toDouble()}?:0.0
        quality.toSortedMap().forEach{(minimum,values)->
            val total=values.sumOf{it}.toDouble()
            ReportBar(if(minimum==0)"Без фильтра" else "$minimum/100",total,scale,statTint(total)," USDT")
            Text(values.size.toString()+" сделок · Win rate "+String.format(java.util.Locale.US,"%.1f%%",100.0*values.count{it.signum()>0}/values.size),style=MaterialTheme.typography.labelSmall)
        }
        Text("Ручные сделки не включены в группы автофильтра.",style=MaterialTheme.typography.labelSmall)
    }
    CoreListSection("Закрытые сделки LIVE","Связанные циклы · последние 10",glyph="timeline")
    results.sortedByDescending{it.optLong("checked")}.take(10).forEach{r->
        CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(11.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            val ok=r.optString("status")=="VERIFIED"
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(r.optString("symbol"),Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                if(ok){val n=r.optString("net").toDoubleOrNull();Text(n?.let{signedStat(it)+" $"}?:"—",color=n?.let{statTint(it)}?:Amber,style=MaterialTheme.typography.titleMedium)}else StatusPill("Сверка",Amber)
            }
            if(ok){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    StatValue("Комиссии",r.optString("fees","—"),Modifier.weight(1f))
                    StatValue("Funding",r.optString("funding","—"),Modifier.weight(1f))
                }
                Text("Сверено · "+java.text.SimpleDateFormat("dd.MM HH:mm",java.util.Locale.getDefault()).format(java.util.Date(r.optLong("closed"))),style=MaterialTheme.typography.labelSmall)
            }else Text(r.optString("reason"),color=Amber,style=MaterialTheme.typography.labelSmall)
        }}
    }
}
