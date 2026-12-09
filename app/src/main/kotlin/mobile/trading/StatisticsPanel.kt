package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private fun fmt(v:Double)=String.format(Locale.US,"%.2f",v)
private fun methodName(s:Setup)=when(s){ Setup.CONTINUATION->"Продолжение тренда"; Setup.REVERSAL->"Разворот"; Setup.BREAKOUT->"Пробой"; Setup.RANGE_BOUNCE->"Диапазон" }
@Composable internal fun StatisticsPanel(manager:StatisticsManager,filterContent:@Composable (Int)->Unit={}) {
    var snapshot by remember { mutableStateOf<StatisticsSnapshot?>(null) }
    var records by remember { mutableStateOf<List<PaperPosition>>(emptyList()) }
    var journal by remember{mutableStateOf<Map<String,VirtualExecutionHistory>>(emptyMap())}
    var error by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(manager,page,refresh) {
        loading=true
        try { val result=withContext(Dispatchers.IO){val rows=manager.closedPage(page*50);Triple(manager.snapshot(),rows,manager.executionHistory(rows.map{it.id}))}; snapshot=result.first; records=result.second;journal=result.third; error=null }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){error=e.message?:"Ошибка статистики"}
        finally{loading=false}
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){Text("Статистика · VIRTUAL",style=MaterialTheme.typography.titleMedium); TextButton(onClick={refresh++},enabled=!loading){Text("Обновить")}}
    if(loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    snapshot?.let { s ->
        val t=s.trading; val m=t.totals
        CoreFrame(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Результат счёта",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                StatusPill("VIRTUAL",CoreLightBlue)
            }
            Text("${if(m.net>0) "+" else ""}${fmt(m.net)} USDT",color=if(m.net<0) Negative else if(m.net>0)Positive else MaterialTheme.colorScheme.onSurface,style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
            Text("Закрытые сделки: ${m.count} · без контрольного P&L",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StatValue("Сделки",m.count.toString(),Modifier.weight(1f))
                MetricTile("Win rate",m.winRate?.let { fmt(it)+"%" }?:"—",Modifier.weight(1f))
                MetricTile("Profit factor",m.profitFactor?.let(::fmt)?:"—",Modifier.weight(1f))
            }
            if(m.count>0)ResultDistribution(m.wins,m.losses,m.flat)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                MetricTile("Комиссии, USDT",fmt(m.fees),Modifier.weight(1f))
                MetricTile("Просадка, USDT",fmt(t.maxClosedDrawdown),Modifier.weight(1f))
            }
            Text("Итог включает предварительные результаты до сверки funding.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        } }
    }
    snapshot?.let{CapitalDynamicsCard(it)}
    filterContent(refresh)
    snapshot?.let{s->
        val t=s.trading;val m=t.totals
        TradeVisualCard("Эффективность методик"){MethodRows(t.byMethod,"USDT")}
        CoreListSection("История закрытых сделок","Страница "+(page+1),records.size,"timeline",if(records.isEmpty())"Нет записей на странице" else null)
        records.forEach { p -> key(p.id){ClosedTradeReport(p,journal[p.id])} }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){TextButton(onClick={page--},enabled=page>0&&!loading){Text("Назад")};Text("Стр. ${page+1}");TextButton(onClick={page++},enabled=(page+1)*50<m.count&&!loading){Text("Далее")}}
    }
}
@Composable private fun MethodRows(rows:Map<MethodKey,ResultStats>,unit:String){
    if(rows.isEmpty()) CoreListSection("Результаты","",0,"timeline","Нет завершённых результатов")
    val scale=rows.values.maxOfOrNull{kotlin.math.abs(it.net)}?:0.0
    rows.entries.sortedWith(compareBy({it.key.setup.name},{it.key.version})).forEach { (k,r)->
        StatMethodCard(methodName(k.setup),k.version,r,unit,scale)
    }
}

@Composable internal fun ForecastStatisticsPanel(manager:StatisticsManager,ledger:SqlLedger){
    var result by remember{mutableStateOf<ForecastMethodStats?>(null)}
    var targets by remember{mutableStateOf<ForecastReportCounts?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    LaunchedEffect(manager,refresh){
        try{val loaded=withContext(Dispatchers.IO){manager.snapshot().forecasts to ledger.forecastReportCounts()};result=loaded.first;targets=loaded.second;error=null}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){error=e.message?:"Статистика недоступна"}
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text("Прогнозы · модель",style=MaterialTheme.typography.titleMedium)
        TextButton(onClick={refresh++}){Text("Обновить")}
    }
    Text("Результаты в R, не биржевая прибыль и не сделки VIRTUAL.",style=MaterialTheme.typography.bodySmall)
    error?.let{Text(it,color=Amber)}
    result?.let{s->
        TradeVisualCard("Результаты прогнозов"){
            val all=s.working.values+s.shadow.values
            val n=all.sumOf{it.count}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StatValue("Завершено",n.toString(),Modifier.weight(1f))
                StatValue("Итог модели",signedStat(all.sumOf{it.net})+" R",Modifier.weight(1f),statTint(all.sumOf{it.net}))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                StatValue("Рабочие",s.working.values.sumOf{it.count}.toString(),Modifier.weight(1f))
                StatValue("Контрольные",s.shadow.values.sumOf{it.count}.toString(),Modifier.weight(1f),CoreLightBlue)
            }
            targets?.let{c->
                Text("Достижение целей · "+c.total+" подтверждённых исходов с tracking",style=MaterialTheme.typography.labelMedium)
                if(c.total>0){
                    c.hits.forEachIndexed{i,h->ReportBar("TP"+(i+1),100.0*h/c.total,100.0,Positive,"%")}
                    ReportBar("SL",100.0*c.stops/c.total,100.0,Negative,"%")
                }else Text("Нет подтверждённых наблюдений",style=MaterialTheme.typography.labelSmall)
            }
            Text("Наблюдения модели, не прибыль торгового счёта.",style=MaterialTheme.typography.labelSmall)
        }
        TradeVisualCard("Рабочие прогнозы"){ForecastMethodBars(s.working)}
        TradeVisualCard("Контрольные прогнозы"){ForecastMethodBars(s.shadow)}
    }
}

@Composable private fun ForecastMethodBars(rows:Map<MethodKey,ResultStats>){
    if(rows.isEmpty())Text("Нет завершённых результатов",style=MaterialTheme.typography.bodySmall)
    val scale=rows.values.maxOfOrNull{kotlin.math.abs(it.net)}?:0.0
    rows.entries.sortedWith(compareBy({it.key.setup.name},{it.key.version})).forEach{(k,r)->
        ReportBar(methodName(k.setup)+" · v"+k.version,r.net,scale,statTint(r.net)," R")
        Text(r.count.toString()+" исходов · +"+r.wins+" / −"+r.losses+" / 0:"+r.flat+" · Win rate "+(r.winRate?.let{fmt(it)+"%"}?:"—"),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
