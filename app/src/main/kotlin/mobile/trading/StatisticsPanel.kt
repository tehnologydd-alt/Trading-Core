package mobile.trading

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
    var capitalExpanded by rememberSaveable{mutableStateOf(false)}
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
    filterContent(refresh)
    snapshot?.let{s->
        val t=s.trading;val m=t.totals
        CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            TextButton(onClick={capitalExpanded=!capitalExpanded},modifier=Modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=0.dp,vertical=4.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    TradeGlyph("wallet")
                    Spacer(Modifier.width(7.dp))
                    Text("Капитал и динамика",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                    Text(if(capitalExpanded)"−" else "+",style=MaterialTheme.typography.titleLarge)
                }
            }
            if(capitalExpanded){
            s.capitalCycle?.let{c->
                Text("Финансовый цикл №"+c.number+" · старт "+fmt(c.startBalance)+" USDT")
                Text("P&L цикла: "+fmt(c.net)+" USDT · снято всего "+fmt(c.withdrawn)+" USDT")
                Text(c.returnPercent?.let{"Доходность цикла: "+fmt(it)+"%"}?: "Доходность цикла недоступна при пополнении или незавершённой сверке",style=MaterialTheme.typography.bodySmall)
            }
            Text("Начальный капитал: ${fmt(t.initialBalance)} USDT · пополнено ${fmt(t.deposits)} USDT")
            if(t.deposits==0.0) Text("Доходность от стартового баланса: ${fmt(m.net/t.initialBalance*100)}%") else Text("Доходность в % не рассчитывается при пополнениях",style=MaterialTheme.typography.bodySmall)
            if(t.points.size<2) Text("Нет данных для графика") else {
                Text("Старт + закрытый P&L (без пополнений и снятий): ${fmt(t.points.last().balance)} USDT")
                val low=t.points.minOf{it.balance}; val high=t.points.maxOf{it.balance}; val span=(high-low).coerceAtLeast(0.01)
                val line=MaterialTheme.colorScheme.primary
                Canvas(Modifier.fillMaxWidth().height(144.dp)) {
                    val pts=t.points.mapIndexed { i,p->Offset(size.width*i/(t.points.size-1),size.height*(1-((p.balance-low)/span).toFloat())) }
                    pts.zipWithNext().forEach{(a,b)->drawLine(line,a,b,strokeWidth=2.dp.toPx())}
                }
                Text("Последние ${t.points.size} точек закрытия; без денежных операций; не equity и не внутридневная просадка.",style=MaterialTheme.typography.bodySmall)
            }
            }
        } }
        CoreListSection("Методики","Закрытые сделки",t.byMethod.size,"target")
        MethodRows(t.byMethod,"USDT")
        CoreListSection("История закрытых сделок","Страница "+(page+1),records.size,"timeline",if(records.isEmpty())"Нет записей на странице" else null)
        records.forEach { p -> CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text("${p.asset} · ${p.side} · ${p.closeReason?:"CLOSED"}")
            Text(if(BookExecution.usesBook(p.id))"Модель стакана" else "Прежняя модель",style=MaterialTheme.typography.labelSmall)
            Text("Вход ${fmt(p.entry)} · выход ${p.exit?.let(::fmt)?:"—"} · TP ${p.hits}/${p.targetCount} · ${p.leverage}×")
            val detail=journal[p.id]
            Text((if(detail?.state=="PENDING")"Предварительный результат " else "Чистый результат ")+fmt(p.realized)+" USDT · комиссии "+fmt(p.fees)+" USDT")
            if(detail!=null){
                Text(if(detail.state=="VERIFIED")"Funding: "+fmt(detail.funding?:0.0)+" USDT · сверено" else "Funding: "+detail.reason,color=if(detail.state=="VERIFIED")MaterialTheme.colorScheme.onSurface else Amber,style=MaterialTheme.typography.labelSmall)
                var show by remember(p.id){mutableStateOf(false)}
                TextButton(onClick={show=!show}){Text(if(show)"Скрыть исполнения" else "Исполнения · "+detail.fills.size)}
                if(show){
                    detail.fills.forEach{f->
                        Text(f.kind+" · "+java.text.SimpleDateFormat("dd.MM HH:mm:ss",Locale.getDefault()).format(java.util.Date(f.time))+" · "+f.quantity+" @ "+f.price+" · комиссия "+f.fee,style=MaterialTheme.typography.bodySmall)
                    }
                    detail.charges.forEach{r->Text("Funding · "+java.util.Date(r.time)+" · объём "+r.quantity+" · "+r.amount+" USDT",style=MaterialTheme.typography.bodySmall)}
                }
            }else if(BookExecution.usesBook(p.id))Text("Прежняя модель · funding не учитывался",style=MaterialTheme.typography.labelSmall)
            p.endedAt?.let { Text(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss",Locale.getDefault()).format(java.util.Date(it))) }
        } } }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){TextButton(onClick={page--},enabled=page>0&&!loading){Text("Назад")};Text("Стр. ${page+1}");TextButton(onClick={page++},enabled=(page+1)*50<m.count&&!loading){Text("Далее")}}
    }
}
@Composable private fun MethodRows(rows:Map<MethodKey,ResultStats>,unit:String){
    if(rows.isEmpty()) CoreListSection("Результаты","",0,"timeline","Нет завершённых результатов")
    rows.entries.sortedWith(compareBy({it.key.setup.name},{it.key.version})).forEach { (k,r)->
        CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text("${methodName(k.setup)} · v${k.version}",style=MaterialTheme.typography.titleMedium)
            Text("${fmt(r.net)} $unit",color=if(r.net<0) Negative else Positive,style=MaterialTheme.typography.titleLarge)
            Text("${r.count} · +${r.wins} / −${r.losses} / 0:${r.flat}",style=MaterialTheme.typography.labelMedium)
            Text("Win rate: ${r.winRate?.let{fmt(it)+"%"}?:"—"}")
        }}
    }
}

@Composable internal fun ForecastStatisticsPanel(manager:StatisticsManager){
    var result by remember{mutableStateOf<ForecastMethodStats?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    LaunchedEffect(manager,refresh){
        try{result=withContext(Dispatchers.IO){manager.snapshot().forecasts};error=null}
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
        CoreListSection("Рабочие прогнозы","Результаты модели",s.working.size,"target")
        MethodRows(s.working,"R")
        CoreListSection("Контроль фильтра","Скрытые прогнозы",s.shadow.size,"target")
        MethodRows(s.shadow,"R")
    }
}
