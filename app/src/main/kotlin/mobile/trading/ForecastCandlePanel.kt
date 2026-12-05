package mobile.trading

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private object CandleHistory {
    private val http=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS).callTimeout(15,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    suspend fun load(c:Candidate,demo:Boolean=false):List<Candle> = withContext(Dispatchers.IO){
        require(c.key.asset.matches(Regex("[A-Z0-9]{1,20}USDT"))&&c.key.timeframeMs==60_000L)
        val start=(c.time-70*60_000L).coerceAtLeast(0)
        val host=if(demo)AccountEnvironment.DEMO.host else AccountEnvironment.LIVE.host
        val url=host+"/fapi/v1/klines?symbol="+c.key.asset+"&interval=1m&startTime="+start+"&limit=180"
        http.newCall(Request.Builder().url(url).build()).execute().use{r->
            check(r.isSuccessful){"Binance HTTP "+r.code}
            val data=JSONArray(checkNotNull(r.body).string())
            val now=System.currentTimeMillis()
            buildList{for(i in 0 until data.length()){
                val k=data.getJSONArray(i);val time=k.getLong(6)
                if(time<now)add(Candle(time,k.getDouble(1),k.getDouble(2),k.getDouble(3),k.getDouble(4)))
            }}
        }
    }
}
@Composable internal fun ForecastCandlePanel(f:TrackedForecast,liveBars:List<Candle>,initiallyExpanded:Boolean,execution:ForecastExecution?=null,onAudit:(TargetObservation.CandleAudit?)->Unit={}){
    val c=f.candidate
    val demo=execution?.demo
    val demoActive=demo?.optString("phase")?.let{it!="DONE"}==true
    var publicChart by rememberSaveable(c.id){mutableStateOf(false)}
    val showDemo=demo!=null&&!publicChart
    if(demo!=null){
        TextButton(onClick={publicChart=!publicChart}){Text(if(showDemo)"Показать исходный прогноз" else "Показать график Binance DEMO")}
        if(showDemo){LaunchedEffect(c.id){onAudit(null)};key(c.id,"demo"){DemoCandleView(f,checkNotNull(demo),demoActive,initiallyExpanded)};return}
    }
    // The original forecast chart must end at the model's own timestamp, not a DEMO execution.
    val visibleEnd=f.endedAt
    var expanded by rememberSaveable(c.id){mutableStateOf(initiallyExpanded)}
    var retry by remember{mutableIntStateOf(0)}
    var history by remember(c.id){mutableStateOf<List<Candle>>(emptyList())}
    var error by remember(c.id){mutableStateOf<String?>(null)}
    var loading by remember(c.id){mutableStateOf(false)}
    LaunchedEffect(c.id,expanded,retry,f.endedAt){
        if(!expanded)return@LaunchedEffect
        var attempts=0
        do{
            loading=history.isEmpty();error=null
            try{history=CandleHistory.load(c,AccountEnvironment.forForecast(c.id)==AccountEnvironment.DEMO)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.message?:"Не удалось загрузить свечи"}
            finally{loading=false}
            val end=f.endedAt
            if(end==null){delay(30_000);continue}
            val finalClose=end-end%60_000L+59_999L
            if(history.any{it.closeTime==finalClose}||end-c.time>90*60_000L)break
            if(++attempts>=4)break
            delay((finalClose+1500L-System.currentTimeMillis()).coerceIn(3000L,65_000L))
        }while(currentCoroutineContext().isActive)
    }
    // REST history is authoritative when both sources contain the same closed candle.
    val bars=(history+liveBars).distinctBy{it.closeTime}.sortedBy{it.closeTime}
    val audit=remember(c,f.enteredAt,f.endedAt,f.hits,bars){
        if(f.enteredAt==null||bars.isEmpty())null else TargetObservation.audit(c.key.side,c.targets,f.enteredAt,f.endedAt,f.hits,bars,System.currentTimeMillis(),c.key.timeframeMs)
    }
    LaunchedEffect(audit){onAudit(audit)}
    val anchor=remember(c,bars){MarketCore().stopAnchor(c,bars)}
    val first=(minOf(c.time,anchor?:c.time)-8*60_000L)
    val last=(visibleEnd?: (c.time+90*60_000L)).coerceAtMost(c.time+90*60_000L)+2*60_000L
    val view=bars.filter{it.closeTime in first..last}
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть свечной график" else "Открыть свечной график")}
    if(expanded){
        if(view.isNotEmpty()){
            ForecastCandleCanvas(f,view,anchor,visibleEnd,false,null,null)
            val format=java.text.SimpleDateFormat("dd.MM HH:mm",java.util.Locale.getDefault())
            Text("M1 · "+format.format(java.util.Date(view.first().closeTime))+" — "+format.format(java.util.Date(view.last().closeTime)),style=MaterialTheme.typography.labelSmall)
            Text(if(anchor!=null)"SL рассчитан от свечи "+format.format(java.util.Date(anchor)) else "Исходная свеча SL не подтверждена",style=MaterialTheme.typography.labelSmall,color=if(anchor==null)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            f.enteredAt?.let{Text("Свеча входа: "+format.format(java.util.Date(it)),style=MaterialTheme.typography.labelSmall)}
            Text("Источник прогноза: "+AccountEnvironment.forForecast(c.id).name+" · не подтверждение исполнений.",style=MaterialTheme.typography.labelSmall)
            if((visibleEnd==null&&System.currentTimeMillis()>last)||(visibleEnd!=null&&visibleEnd>last))Text("Показано начало прогноза (до 90 минут после сигнальной свечи).",style=MaterialTheme.typography.labelSmall)
            fun labels(xs:Set<Int>)=if(xs.isEmpty())"нет" else xs.sorted().joinToString{"TP"+(it+1)}
            Text("Сохранённый результат по сделкам рынка: "+labels((0 until f.hits).toSet())+". Это наблюдение, не исполнение ордера.",style=MaterialTheme.typography.bodySmall)
            audit?.let{a->
                Text("M1 внутри интервала: "+labels(a.confirmed),style=MaterialTheme.typography.labelMedium)
                val boundary=a.possible-a.confirmed
                if(boundary.isNotEmpty())Text("Касания в пограничных свечах: "+labels(boundary)+" · порядок внутри минуты по OHLC неизвестен.",style=MaterialTheme.typography.labelSmall)
                if(a.missing>0)Text("Сверка неполная: отсутствует "+a.missing+" M1, включая незакрытую минуту при наличии.",color=Amber,style=MaterialTheme.typography.bodySmall)
                else if(a.conflict)Text("РАСХОЖДЕНИЕ: сохранённые касания не подтверждаются диапазоном всех свечей M1. Результат требует сверки.",color=Negative,style=MaterialTheme.typography.bodySmall)
                else if(f.endedAt!=null)Text("Диапазон закрытых M1 согласуется с сохранёнными касаниями. Это не подтверждение порядка сделок.",style=MaterialTheme.typography.labelSmall)
            }
        }else if(!loading)Text("Свечи недоступны — только сохранённые уровни.",color=Amber,style=MaterialTheme.typography.bodySmall)
        if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=Amber,style=MaterialTheme.typography.bodySmall);TextButton(onClick={retry++}){Text("Повторить")}}
    }
    val levels=listOf("SL" to c.invalidation,"Плановый вход" to c.referencePrice)+c.targets.mapIndexed{i,p->"TP"+(i+1) to p}
    levels.forEach{(label,p)->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(label,color=if(label=="SL")Negative else if(label.startsWith("TP"))Positive else MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelMedium);Text(price(p)+" USDT",style=MaterialTheme.typography.labelMedium)}}
}
@Composable private fun ForecastCandleCanvas(f:TrackedForecast,bars:List<Candle>,anchor:Long?,visibleEnd:Long?,demoActive:Boolean,trailPrice:Double?,trailAt:Long?){
    val c=f.candidate
    val entryColor=MaterialTheme.colorScheme.primary
    val grid=MaterialTheme.colorScheme.outline.copy(alpha=.2f)
    val prices=bars.flatMap{listOf(it.high,it.low)}+c.targets+listOf(c.invalidation,c.referencePrice)+(f.entry?.let{listOf(it)}?:emptyList())+(f.exit?.let{listOf(it)}?:emptyList())+listOfNotNull(trailPrice)
    val low=prices.min();val high=prices.max();val span=(high-low).coerceAtLeast(high*.00001)
    Canvas(Modifier.fillMaxWidth().height(240.dp)){
        val first=bars.first().closeTime-60_000L;val last=bars.last().closeTime+1
        val duration=(last-first).coerceAtLeast(60_000L)
        val margin=8.dp.toPx()
        fun x(t:Long)=((t-first).toDouble()/duration).toFloat().coerceIn(0f,1f)*size.width
        fun y(p:Double)=margin+(size.height-2*margin)*(1-((p-low)/span).toFloat())
        val start=x(f.enteredAt?:c.time)
        val end=x(visibleEnd?:last)
        val entry=y(c.referencePrice);val stop=y(c.invalidation);val tp=y(c.targets.last())
        if(end>start){
            drawRect(Positive.copy(alpha=.10f),Offset(start,minOf(entry,tp)),Size(end-start,abs(entry-tp)))
            drawRect(Negative.copy(alpha=.10f),Offset(start,minOf(entry,stop)),Size(end-start,abs(entry-stop)))
        }
        for(i in 1..4)drawLine(grid,Offset(0f,size.height*i/5),Offset(size.width,size.height*i/5))
        val w=(size.width*60000f/duration*.6f).coerceAtLeast(.6f)
        bars.forEach{b->
            val px=x(b.closeTime-30_000);val ink=if(b.close>=b.open)Positive else Negative
            drawLine(ink,Offset(px,y(b.high)),Offset(px,y(b.low)),strokeWidth=1.dp.toPx())
            drawRect(ink,Offset(px-w/2,minOf(y(b.open),y(b.close))),Size(w,abs(y(b.open)-y(b.close)).coerceAtLeast(1.dp.toPx())))
        }
        if(trailPrice!=null){val trailX=x(trailAt?.takeIf{it>0}?:last);drawLine(Amber,Offset(trailX,y(trailPrice)),Offset(size.width,y(trailPrice)),strokeWidth=2.dp.toPx())}
        val levelStart=x(c.time)
        c.targets.forEach{drawLine(Positive,Offset(levelStart,y(it)),Offset(maxOf(levelStart,end),y(it)),strokeWidth=1.dp.toPx())}
        drawLine(entryColor,Offset(levelStart,entry),Offset(maxOf(levelStart,end),entry),strokeWidth=1.5.dp.toPx())
        drawLine(Negative,Offset(x(anchor?:c.time),stop),Offset(maxOf(levelStart,end),stop),strokeWidth=1.5.dp.toPx())
        anchor?.let{t->bars.firstOrNull{it.closeTime==t}?.let{b->
            val px=x(t-30_000);val py=y(if(c.key.side==Side.LONG)b.low else b.high)
            drawCircle(Negative,4.dp.toPx(),Offset(px,py),style=androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
            drawLine(Negative,Offset(px,py),Offset(px,stop),strokeWidth=1.dp.toPx())
        }}
        f.enteredAt?.let{t->if(t in first..last&&f.entry!=null){
            val px=x(t);drawLine(entryColor.copy(alpha=.6f),Offset(px,0f),Offset(px,size.height));drawCircle(Color.White,3.dp.toPx(),Offset(px,y(checkNotNull(f.entry))))
        }}
        if(!demoActive&&visibleEnd==f.endedAt)f.endedAt?.let{t->if(t in first..last&&f.exit!=null)drawCircle(if(f.status==ForecastStatus.STOP)Negative else Positive,4.dp.toPx(),Offset(x(t),y(checkNotNull(f.exit))))}
    }
}

@Composable private fun DemoCandleView(f:TrackedForecast,demo:org.json.JSONObject,active:Boolean,initiallyExpanded:Boolean){
    val c=f.candidate
    var expanded by rememberSaveable{mutableStateOf(initiallyExpanded)}
    var bars by remember{mutableStateOf<List<Candle>>(emptyList())}
    var error by remember{mutableStateOf<String?>(null)}
    var retry by remember{mutableIntStateOf(0)}
    LaunchedEffect(expanded,active,retry){
        if(!expanded)return@LaunchedEffect
        do{
            try{bars=CandleHistory.load(c,true);error=null}
            catch(ex:CancellationException){throw ex}
            catch(ex:Exception){error=ex.message?:"Свечи DEMO недоступны"}
            if(active)delay(30_000)
        }while(active&&currentCoroutineContext().isActive)
    }
    val entry=demo.optString("avgPrice").toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}
    val entered=demo.optLong("entryExchangeTime",0).takeIf{it>0}
    val plan=demo.optJSONArray("plan")
    val targets=demo.optJSONObject("targetResults")
    val prices=if(plan==null)emptyList()else (0 until plan.length()).mapNotNull{i->
        val actual=targets?.optJSONObject(i.toString())?.optString("price")?.toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}
        actual?:plan.optJSONObject(i)?.optString("p")?.toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}
    }
    val now=System.currentTimeMillis()
    val stop=demo.optString("activeStopPrice").toDoubleOrNull()?.takeIf{it.isFinite()&&it>0&&active&&demo.optString("slStatus")=="NEW"&&now-demo.optLong("slCheckedAt",0) in 0..30_000}
    val from=entered?.minus(15*60_000L)?:c.time-15*60_000L
    val view=bars.filter{it.closeTime>=from}.takeLast(100)
    Text("Binance DEMO · M1",style=MaterialTheme.typography.titleSmall)
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть график DEMO" else "Открыть график DEMO")}
    if(expanded){
        if(view.isNotEmpty()){
            val all=view.flatMap{listOf(it.high,it.low)}+prices+listOfNotNull(entry,stop)
            val lo=all.min();val hi=all.max();val span=(hi-lo).coerceAtLeast(hi*.00001)
            val entryInk=MaterialTheme.colorScheme.primary
            val grid=MaterialTheme.colorScheme.outline.copy(alpha=.2f)
            Canvas(Modifier.fillMaxWidth().height(240.dp)){
                val start=view.first().closeTime-59_999L;val end=view.last().closeTime+1
                val dur=(end-start).coerceAtLeast(60_000)
                fun x(t:Long)=((t-start).toDouble()/dur).toFloat().coerceIn(0f,1f)*size.width
                fun y(v:Double)=8.dp.toPx()+(size.height-16.dp.toPx())*(1-((v-lo)/span).toFloat())
                for(i in 1..4)drawLine(grid,Offset(0f,size.height*i/5),Offset(size.width,size.height*i/5))
                val w=(size.width*60000f/dur*.6f).coerceAtLeast(.6f)
                view.forEach{b->
                    val px=x(b.closeTime-30_000);val ink=if(b.close>=b.open)Positive else Negative
                    drawLine(ink,Offset(px,y(b.high)),Offset(px,y(b.low)),strokeWidth=1.dp.toPx())
                    drawRect(ink,Offset(px-w/2,minOf(y(b.open),y(b.close))),Size(w,abs(y(b.open)-y(b.close)).coerceAtLeast(1.dp.toPx())))
                }
                val levelStart=entered?.let{ x(it) }?:0f
                prices.forEach{drawLine(Positive.copy(alpha=.7f),Offset(levelStart,y(it)),Offset(size.width,y(it)),strokeWidth=1.dp.toPx())}
                entry?.let{drawLine(entryInk,Offset(levelStart,y(it)),Offset(size.width,y(it)),strokeWidth=1.5.dp.toPx());if(entered!=null&&entered in start..end)drawCircle(Color.White,3.dp.toPx(),Offset(levelStart,y(it)))}
                stop?.let{drawLine(Negative,Offset(levelStart,y(it)),Offset(size.width,y(it)),strokeWidth=1.5.dp.toPx())}
            }
            val fmt=java.text.SimpleDateFormat("dd.MM HH:mm",java.util.Locale.getDefault())
            Text("Свечи DEMO: "+fmt.format(java.util.Date(view.first().closeTime))+" — "+fmt.format(java.util.Date(view.last().closeTime)),style=MaterialTheme.typography.labelSmall)
        }else if(error==null)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text("DEMO: "+it,color=Amber,style=MaterialTheme.typography.bodySmall);TextButton(onClick={retry++}){Text("Повторить")}}
    }
    Text("Фактическая цена входа: "+(entry?.let{price(it)}?:"не подтверждена"),style=MaterialTheme.typography.bodySmall)
    Text("Действующий SL: "+(stop?.let{price(it)}?:"нет свежего подтверждения"),style=MaterialTheme.typography.bodySmall,color=if(stop==null)Amber else Negative)
    Text("Линии TP — уровни ордеров/плана DEMO, не отметки исполнения. Статусы проверяются отдельно. Публичные свечи не подмешиваются.",style=MaterialTheme.typography.labelSmall)
}
