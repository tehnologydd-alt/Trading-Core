package mobile.trading

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import core.AccountEnvironment
import core.DemoProtocol
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Date
import java.util.concurrent.TimeUnit

private fun money(v:BigDecimal)=v.setScale(4,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
private fun amount(j:JSONObject,k:String)=j.getString(k).toBigDecimal()
private data class DemoClosed(val signal:String,val cycle:JSONObject,val result:JSONObject?)
private suspend fun closedDemo(context:Context)=withContext(Dispatchers.IO){
    val (api,secret)=DemoVault(context,AccountEnvironment.DEMO).read()
    try{
        val account=demoFingerprint(api)
        DemoExecutionArchive(context).use{db->
            val results=db.settlements(account)
            (db.allCycles()+DemoAutoStore(context).states()).filter{it.optString("account")==account}
                .associateBy{it.getString("signal")}.values
                .filter{it.optString("phase")=="DONE"&&it.optString("filled").toBigDecimalOrNull()?.signum()==1}
                .map{DemoClosed(it.getString("signal"),it,results[it.getString("signal")])}
                .sortedByDescending{it.result?.optLong("closed",0)?.takeIf{v->v>0}?:it.cycle.optLong("flatConfirmedAt",0)}
        }
    }finally{secret.fill(0)}
}
@Composable internal fun DemoClosedHistory(context:Context,historyRefresh:Int=0){
    var rows by remember{mutableStateOf<List<DemoClosed>?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var count by remember{mutableIntStateOf(30)}
    LaunchedEffect(context,historyRefresh){
        while(true){
            try{rows=closedDemo(context);error=null}
            catch(e:CancellationException){throw e}
            catch(e:Exception){rows=null;error=e.message?:"История DEMO недоступна"}
            delay(5000)
        }
    }
    CoreListSection("Закрытые сделки DEMO","Связанные циклы тестового счёта",glyph="timeline")
    error?.let{Text(it,color=Amber)}
    rows?.let{all->
        val verified=all.mapNotNull{it.result?.takeIf{r->r.optString("status")=="VERIFIED"}}
        val nets=verified.map{amount(it,"net")}
        val net=nets.sumOf{it}
        val wins=nets.count{it.signum()>0};val losses=nets.count{it.signum()<0}
        val gain=nets.filter{it.signum()>0}.sumOf{it};val loss=nets.filter{it.signum()<0}.sumOf{it}.abs()
        CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(if(verified.isEmpty())"—" else money(net)+" USDT",style=MaterialTheme.typography.headlineMedium,color=if(net.signum()<0)Negative else Positive)
            Text("Сверенные торговые циклы · DEMO",style=MaterialTheme.typography.labelMedium)
            Text("Ожидают сверки "+(all.size-verified.size),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                StatValue("Сверено",verified.size.toString(),Modifier.weight(1f))
                MetricTile("Win rate",if(nets.isEmpty())"—" else money(BigDecimal(wins*100).divide(BigDecimal(nets.size),2,RoundingMode.HALF_UP))+"%",Modifier.weight(1f))
                MetricTile("Profit factor",if(loss.signum()==0)"—" else money(gain.divide(loss,4,RoundingMode.HALF_UP)),Modifier.weight(1f))
            }
            ResultDistribution(wins,losses,nets.size-wins-losses)
            if(verified.isNotEmpty())ReportCurve(verified.map{it.optLong("closed") to amount(it,"net").toDouble()},"Сверенный накопленный P&L · DEMO",statTint(net.toDouble()))
            if(verified.isNotEmpty()){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    listOf("P&L" to "pnl","Комиссии" to "fees","Funding" to "funding").forEach{(label,k)->
                        val v=verified.sumOf{amount(it,k)}
                        StatValue(label,money(v),Modifier.weight(1f),statTint(v.toDouble()))
                    }
                }
            }
        }}
        all.take(count).forEach{row->
            val s=row.cycle;val result=row.result
            CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    Text(s.optString("symbol"),Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                    val long=s.optString("side")=="BUY"
                    StatusPill(if(long)"LONG" else "SHORT",if(long)Positive else Negative)
                    if(result?.optString("status")=="VERIFIED")Text(money(amount(result,"net"))+" $",style=MaterialTheme.typography.titleMedium,color=statTint(amount(result,"net").toDouble()))
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    StatValue("Вход",s.optString("avgPrice","—"),Modifier.weight(1f))
                    StatValue("Объём",s.optString("filled","—"),Modifier.weight(1f))
                    StatValue("Плечо",s.optString("actualLeverage","—")+"×",Modifier.weight(.7f))
                }
                if(result?.optString("status")=="VERIFIED"){
                    val n=amount(result,"net")
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        StatValue("Комиссии",money(amount(result,"fees")),Modifier.weight(1f))
                        StatValue("Funding",money(amount(result,"funding")),Modifier.weight(1f))
                    }
                    Text("Закрытие "+Date(result.getLong("closed")),style=MaterialTheme.typography.labelSmall)
                }else Text("Ожидается сверка: "+(result?.optString("reason")?.ifBlank{"ожидание"}?:"ожидание"),color=Amber)
                DemoGoalEvidence(s,System.currentTimeMillis())
            }}
        }
        if(count<all.size)TextButton(onClick={count+=30}){Text("Ещё сделки")}
        if(all.isEmpty())CoreListSection("История DEMO","",0,"timeline","Нет завершённых связанных сделок.")
    }
}
private data class LiveIncome(val time:Long,val symbol:String,val type:String,val asset:String,val income:BigDecimal,val id:String)
private data class LiveIncomeSnapshot(val rows:List<LiveIncome>,val complete:Boolean,val from:Long,val to:Long)
private suspend fun liveIncome(context:Context)=withContext(Dispatchers.IO){
    val vault=DemoVault(context,AccountEnvironment.LIVE)
    val (api,key)=vault.read()
    try{
        val env=AccountEnvironment.LIVE
        val http=OkHttpClient.Builder().callTimeout(15,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
        fun get(path:String,query:String=""):String{
            require(path in setOf("/fapi/v1/time","/fapi/v1/income"))
            val req=Request.Builder().url(env.host+path+if(query.isEmpty())"" else "?"+query).apply{if(path.endsWith("/income"))header("X-MBX-APIKEY",api)}.get().build()
            check(req.url.host==env.hostname)
            return http.newCall(req).execute().use{r->
                val raw=r.body?.string().orEmpty()
                check(r.isSuccessful){"LIVE HTTP "+r.code+" · Binance "+runCatching{JSONObject(raw).optInt("code")}.getOrDefault(0)}
                raw
            }
        }
        val end=JSONObject(get("/fapi/v1/time")).getLong("serverTime")
        val start=end-86_400_000L
        val query="startTime="+start+"&endTime="+end+"&limit=1000&timestamp="+end+"&recvWindow=5000"
        val raw=JSONArray(get("/fapi/v1/income",query+"&signature="+BinanceSigning.signature(key,query)))
        val relevant=setOf("REALIZED_PNL","COMMISSION","FUNDING_FEE","INSURANCE_CLEAR")
        val rows=(0 until raw.length()).map{raw.getJSONObject(it)}.filter{it.getString("incomeType") in relevant}.map{
            LiveIncome(it.getLong("time"),it.optString("symbol"),it.getString("incomeType"),it.getString("asset"),it.getString("income").toBigDecimal(),it.getString("tranId"))
        }
        check(rows.all{it.time in start..end})
        val unique=rows.distinct()
        check(unique.map{it.type to it.id}.distinct().size==unique.size){"Неоднозначные записи LIVE"}
        LiveIncomeSnapshot(unique.sortedByDescending{it.time},raw.length()<1000,start,end)
    }finally{key.fill(0)}
}
@Composable internal fun LiveIncomeHistory(context:Context,historyRefresh:Int=0){
    var snapshot by remember{mutableStateOf<LiveIncomeSnapshot?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf(false)}
    var count by remember{mutableIntStateOf(30)}
    LaunchedEffect(context,refresh,historyRefresh){
        busy=true
        try{snapshot=liveIncome(context);error=null}
        catch(e:CancellationException){throw e}
        catch(e:Exception){snapshot=null;error=e.message?:"История LIVE недоступна"}
        finally{busy=false}
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text("LIVE · доходы Binance",style=MaterialTheme.typography.titleMedium)
        TextButton(onClick={refresh++},enabled=!busy){Text("Обновить")}
    }
    Text("Последние 24 часа · весь подключённый счёт · только чтение. Это финансовые операции, не реконструкция завершённых сделок.",style=MaterialTheme.typography.bodySmall)
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let{Text(it,color=Amber)}
    snapshot?.let{s->
        Text(Date(s.from).toString()+" — "+Date(s.to),style=MaterialTheme.typography.labelSmall)
        if(!s.complete)Text("Достигнут лимит API: история неполная, итог не рассчитан.",color=Amber)
        if(s.complete){
            s.rows.groupBy{it.asset}.forEach{(asset,rows)->
                CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    val total=rows.sumOf{it.income}
                    Text("Итог торговых операций · "+asset,style=MaterialTheme.typography.labelMedium)
                    Text(money(total)+" "+asset,style=MaterialTheme.typography.headlineMedium,color=statTint(total.toDouble()))
                    ReportCurve(rows.map{it.time to it.income.toDouble()},"Накопленные операции · "+asset,statTint(total.toDouble()))
                    val scale=rows.groupBy{it.type}.values.maxOfOrNull{g->g.sumOf{it.income}.abs().toDouble()}?:0.0
                    listOf("REALIZED_PNL" to "Реализованный P&L","COMMISSION" to "Комиссии (со знаком)","FUNDING_FEE" to "Funding","INSURANCE_CLEAR" to "Страховое списание").forEach{(type,label)->
                        val v=rows.filter{it.type==type}.sumOf{it.income}.toDouble()
                        ReportBar(label,v,scale,statTint(v)," "+asset)
                    }
                }}
            }
        }
        s.rows.take(count).forEach{row->
            CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text(row.symbol.ifBlank{"Счёт"}+" · "+row.type,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                    Text(money(row.income)+" "+row.asset,color=if(row.income.signum()<0)Negative else Positive,style=MaterialTheme.typography.titleSmall)
                }
                Text(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss",java.util.Locale.getDefault()).format(Date(row.time)),style=MaterialTheme.typography.labelSmall)
            }}
        }
        if(count<s.rows.size)TextButton(onClick={count+=30}){Text("Ещё операции")}
        if(s.rows.isEmpty())CoreListSection("Финансовые операции","Последние 24 часа",0,"wallet","За период нет записей")
    }
    CoreDetails("О финансовых операциях","Win rate и число завершённых LIVE-сделок не рассчитываются из отдельных платежей. Сверенные связанные циклы показаны отдельно.")
}
