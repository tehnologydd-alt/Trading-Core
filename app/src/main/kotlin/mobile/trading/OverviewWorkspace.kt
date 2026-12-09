package mobile.trading

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import core.*
import java.util.Locale
import kotlin.math.abs

/** Presentation only; identical freshness gates to the existing market dashboard. */
internal data class OverviewHealth(val trades:Boolean,val book:Boolean,val analysis:Boolean)
internal fun overviewAge(age:Long?,sampled:Long?,now:Long):Long? =
    if(age==null||sampled==null)null else age+(now-sampled).coerceAtLeast(0)
internal fun overviewHealth(m:FeedStatus?,running:Boolean,now:Long):OverviewHealth{
    if(m==null||!running)return OverviewHealth(false,false,false)
    val trades=m.price!=null&&FeedWatchdog.tradeFresh(overviewAge(m.tradeAge,m.sampledElapsedMs,now))
    val book=m.executionBook!=null&&overviewAge(m.depthAge,m.sampledElapsedMs,now)?.let{it in 0L..1000L}==true
    return OverviewHealth(trades,book,trades&&m.flow!=null)
}
private val OverviewInset=Color(0xFF101B27)
@Composable private fun OverviewTile(label:String,value:String,modifier:Modifier=Modifier,tint:Color=MaterialTheme.colorScheme.onSurface){
    Column(modifier.background(OverviewInset,RoundedCornerShape(8.dp)).padding(9.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
        Text(label,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold,color=tint)
    }
}
@Composable private fun OverviewDot(tint:Color){Box(Modifier.size(7.dp).background(tint,RoundedCornerShape(5.dp)))}
private fun overviewChecks(favorites:List<String>,markets:Map<String,FeedStatus>,running:Boolean,now:Long):List<Pair<String,Int>>{
    val h=favorites.map{overviewHealth(markets[it],running,now)}
    return listOf("Рынок" to h.count{it.trades},"Стакан" to h.count{it.book},"Анализ" to h.count{it.analysis})
}
@Composable internal fun OverviewMonitorCard(s:MonitorStatus,source:String,favorites:List<String>,markets:Map<String,FeedStatus>,now:Long,onSystem:()->Unit){
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                TradeGlyph("timeline")
                Column(Modifier.weight(1f)){
                    Text("Фоновое наблюдение",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                    Text(if(s.running)"Система работает" else if(s.busy)"Запуск" else "Наблюдение остановлено",style=MaterialTheme.typography.labelSmall,color=if(s.running)Positive else Amber)
                }
                TextButton(onClick=onSystem){Text("›",style=MaterialTheme.typography.headlineSmall)}
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                overviewChecks(favorites,markets,s.running,now).forEach{(label,n)->
                    Column(Modifier.weight(1f).background(OverviewInset,RoundedCornerShape(8.dp)).padding(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text(label,style=MaterialTheme.typography.labelSmall)
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            val ok=s.running&&favorites.isNotEmpty()&&n==favorites.size
                            OverviewDot(if(ok)Positive else Amber)
                            Text(if(!s.running)"Пауза" else "$n/"+favorites.size,style=MaterialTheme.typography.labelMedium,color=if(ok)Positive else Amber)
                        }
                    }
                }
            }
            Text("Потоки рынка · "+source,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(!s.running)Text(s.detail,color=Amber,style=MaterialTheme.typography.labelSmall)
        }
    }
}
@Composable internal fun OverviewForecasts(source:String,summary:LedgerSummary?,onOpen:()->Unit){
    TradingCard("Прогнозы · "+source,"target"){
        Text("Сводка рынка",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            OverviewTile("Рабочие",summary?.working?.toString()?:"—",Modifier.weight(1f),Positive)
            OverviewTile("Контроль",summary?.shadow?.toString()?:"—",Modifier.weight(1f),CoreLightBlue)
            OverviewTile("Завершено",summary?.completed?.toString()?:"—",Modifier.weight(1f))
        }
        TextButton(onClick=onOpen,modifier=Modifier.align(Alignment.End)){Text("Прогнозы  ›")}
    }
}
@Composable internal fun OverviewWallet(a:PaperAccount?,enabled:Boolean?,onOpen:()->Unit){
    TradingCard("Виртуальный счёт","wallet"){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Column(Modifier.weight(1f)){
                Text("Баланс VIRTUAL",style=MaterialTheme.typography.labelSmall)
                Text(tradeMoney(a?.balance)+" USDT",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
            }
            Column(horizontalAlignment=Alignment.End){
                Text(if(enabled==true)"Автовход вкл." else if(enabled==false)"Автовход выкл." else "Загрузка",style=MaterialTheme.typography.labelSmall,color=if(enabled==true)Positive else Amber)
                Text("Открыто позиций",style=MaterialTheme.typography.labelSmall)
                Text(a?.open?.toString()?:"—",style=MaterialTheme.typography.titleLarge,color=CoreLightBlue)
            }
        }
        if(a!=null&&a.balance>0)TradingBar((a.reserved/a.balance).coerceIn(0.0,1.0),CoreLightBlue)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Маржа "+tradeMoney(a?.reserved)+" $",style=MaterialTheme.typography.labelSmall);Text("Доступно "+tradeMoney(a?.available)+" $",style=MaterialTheme.typography.labelSmall)}
        Text("Учтённый баланс · без плавающего P&L",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick=onOpen,modifier=Modifier.align(Alignment.End)){Text("Торговля VIRTUAL  ›")}
    }
}
@Composable internal fun OverviewFavorites(favorites:List<String>,markets:Map<String,FeedStatus>,selected:String,running:Boolean,now:Long,onSelect:(String)->Unit,onEdit:()->Unit){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text("Избранное · "+favorites.size+"/3",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        TextButton(onClick=onEdit){Text("Активы")}
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
        favorites.forEach{symbol->key(symbol){
            val m=markets[symbol]
            val h=overviewHealth(m,running,now)
            val shown=retainedDisplay(m?.price?.takeIf{h.trades},symbol,m?.environment)
            val active=symbol==selected
            Surface(onClick={onSelect(symbol)},modifier=Modifier.weight(1f).testTag("overview-asset-"+symbol),shape=RoundedCornerShape(9.dp),color=if(active)Color(0xFF173C61) else CoreSurface,contentColor=MaterialTheme.colorScheme.onSurface,border=BorderStroke(1.dp,if(active)CoreLightBlue else CoreBorder)){
                Column(Modifier.padding(8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        OverviewDot(if(h.analysis)Positive else Amber)
                        Text(symbol.removeSuffix("USDT"),Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.Bold,maxLines=1)
                        if(active)Text("✓",color=CoreLightBlue,style=MaterialTheme.typography.labelSmall)
                    }
                    Text((shown.value?:m?.price)?.let(::price)?:"—",style=MaterialTheme.typography.labelMedium,color=if(!shown.fresh)Amber else if(active)CoreLightBlue else MaterialTheme.colorScheme.onSurface)
                    Text(if(h.analysis)"В потоке" else if(!running)"Пауза" else "Ожидание",style=MaterialTheme.typography.labelSmall,color=if(h.analysis)Positive else Amber)
                }
            }
        }}
    }
}
@Composable internal fun OverviewMarketCards(m:FeedStatus,running:Boolean,now:Long,onSystem:()->Unit){
    val h=overviewHealth(m,running,now)
    val shownPrice=retainedDisplay(m.price?.takeIf{h.trades},m.environment,m.symbol)
    val shownBook=retainedDisplay(m.executionBook?.takeIf{h.book},m.environment,m.symbol)
    val shownCandles=retainedDisplay(m.candles.takeIf{it.isNotEmpty()},m.environment,m.symbol)
    val shownFlow=retainedDisplay(m.flow?.takeIf{h.analysis},m.environment,m.symbol)
    val b=shownBook.value?:m.executionBook
    val bid=b?.bids?.firstOrNull()?.price
    val ask=b?.asks?.firstOrNull()?.price
    CoreFrame(Modifier.fillMaxWidth().testTag("overview-market-"+m.symbol)){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(m.symbol,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    Text("Binance Futures · "+m.environment.name+" · M1",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StatusPill(if(h.analysis)"В потоке" else "Пауза",if(h.analysis)Positive else Amber)
            }
            Text((shownPrice.value?:m.price)?.let{price(it)+" USDT"}?:"—",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold,color=if(shownPrice.fresh)MaterialTheme.colorScheme.onSurface else Amber)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf(Triple("BID · продажа",bid,Positive),Triple("ASK · покупка",ask,Negative)).forEach{(label,v,tint)->
                    Column(Modifier.weight(1f).background(if(tint==Positive)Color(0xFF102B29) else Color(0xFF30212B),RoundedCornerShape(8.dp)).padding(9.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text(label,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(v?.let(::price)?:"—",style=MaterialTheme.typography.titleMedium,color=if(shownBook.fresh)tint else Amber)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Спред",style=MaterialTheme.typography.labelSmall);Text(if(bid!=null&&ask!=null)price(ask-bid)+" USDT" else "—",color=if(shownBook.fresh)MaterialTheme.colorScheme.onSurface else Amber,style=MaterialTheme.typography.labelMedium)}
            Column(Modifier.fillMaxWidth().background(Color(0xFF0C1520),RoundedCornerShape(8.dp)).padding(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("График цены",style=MaterialTheme.typography.labelSmall);Text("M1",style=MaterialTheme.typography.labelSmall,color=CoreLightBlue)}
                OverviewCandleChart(shownCandles.value.orEmpty())
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Источник цены",style=MaterialTheme.typography.labelSmall);Text(if(shownPrice.fresh)"Рыночный поток · актуальна" else if(shownPrice.value!=null||m.price!=null)"Последняя известная" else "Ожидаем цену",style=MaterialTheme.typography.labelSmall,color=if(shownPrice.fresh)Positive else Amber)}
            if(!shownBook.fresh)Text("Стакан не актуален",style=MaterialTheme.typography.labelSmall,color=Amber)
        }
    }
    TradingCard("Состояние рынка","timeline"){
        Text(m.symbol+" · "+m.environment.name+" · M1",style=MaterialTheme.typography.labelSmall)
        val phase=when(m.phase){Phase.UP->"Восходящий тренд";Phase.DOWN->"Нисходящий тренд";Phase.RANGE->"Диапазон";Phase.TRANSITION->"Переходная";else->"Не определена"}
        Column(Modifier.fillMaxWidth().background(OverviewInset,RoundedCornerShape(8.dp)).padding(10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            Text("Рыночная фаза",style=MaterialTheme.typography.labelSmall)
            Text(phase,style=MaterialTheme.typography.titleMedium,color=if(h.analysis)CoreLightBlue else Amber)
            OverviewPhaseDiagram(m.phase)
            Text(when(m.phase){Phase.UP->"Восходящая структура";Phase.DOWN->"Нисходящая структура";Phase.RANGE->"Движение внутри ценового диапазона";Phase.TRANSITION->"Переходная структура";else->"Недостаточно данных о структуре"},style=MaterialTheme.typography.labelSmall)
            Text(when(m.reason){"INSUFFICIENT_HISTORY"->"Недостаточно истории";"STALE_OR_GAPPED_CANDLES"->"Свечи устарели или есть пропуск";"STALE_OR_MISSING_FLOW"->"Нет актуального потока";"NO_CONFIRMED_SETUP"->"Нет подтверждённого сигнала";"CANDIDATES"->"Найдены кандидаты";""->"Ожидание данных";else->m.reason},style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OverviewFlowMeter("Дисбаланс стакана",shownFlow.value?.imbalance,shownFlow.fresh)
        OverviewFlowMeter("Дельта сделок",shownFlow.value?.tradeDelta,shownFlow.fresh)
        HorizontalDivider(color=CoreBorder)
        Text(if(shownFlow.fresh)"✓ Рыночный поток актуален" else "Поток ожидает обновления",color=if(shownFlow.fresh)Positive else Amber,style=MaterialTheme.typography.labelMedium)
    }
    Surface(onClick=onSystem,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(13.dp),color=CoreSurface,contentColor=MaterialTheme.colorScheme.onSurface,border=BorderStroke(1.dp,CoreBorder)){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){TradeGlyph("timeline");Spacer(Modifier.width(6.dp));Column(Modifier.weight(1f)){Text("Диагностика потока",style=MaterialTheme.typography.titleMedium);Text(m.symbol+" · "+m.environment.name,style=MaterialTheme.typography.labelSmall)};Text("›",color=CoreLightBlue)}
            OverviewLatency(m,running,now)
        }
    }
}
@Composable internal fun OverviewCandleChart(all:List<Candle>){
    val candles=all.takeLast(60)
    if(candles.isEmpty()){Box(Modifier.fillMaxWidth().height(150.dp),contentAlignment=Alignment.Center){Text("Ожидаем свечи",style=MaterialTheme.typography.bodySmall)};return}
    val lo=candles.minOf{it.low};val hi=candles.maxOf{it.high}
    val span=(hi-lo).coerceAtLeast(hi*.00001)
    val floor=lo-span*.06;val ceiling=hi+span*.06;val range=ceiling-floor
    Row(Modifier.fillMaxWidth().height(158.dp).testTag("overview-candle-chart"),horizontalArrangement=Arrangement.spacedBy(5.dp)){
        Canvas(Modifier.weight(1f).fillMaxHeight()){
            fun y(p:Double)=size.height*(1-((p-floor)/range).toFloat())
            for(i in 0..4){val py=size.height*i/4;drawLine(CoreBorder,Offset(0f,py),Offset(size.width,py),strokeWidth=.7.dp.toPx())}
            val cell=size.width/candles.size
            candles.forEachIndexed{i,c->
                val x=cell*(i+.5f);val ink=if(c.close>=c.open)Positive else Negative
                drawLine(ink,Offset(x,y(c.high)),Offset(x,y(c.low)),strokeWidth=1.dp.toPx())
                drawRect(ink,Offset(x-cell*.3f,minOf(y(c.open),y(c.close))),Size((cell*.6f).coerceAtLeast(.7f),abs(y(c.close)-y(c.open)).coerceAtLeast(1.dp.toPx())))
            }
        }
        Column(Modifier.width(63.dp).fillMaxHeight(),verticalArrangement=Arrangement.SpaceBetween,horizontalAlignment=Alignment.End){for(i in 0..4)Text(price(ceiling-range*i/4),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)}
    }
    val fmt=java.text.SimpleDateFormat("HH:mm",Locale.getDefault())
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(fmt.format(java.util.Date(candles.first().closeTime)),style=MaterialTheme.typography.labelSmall);Text(fmt.format(java.util.Date(candles.last().closeTime)),style=MaterialTheme.typography.labelSmall)}
    Text("Закрытые свечи M1 · "+candles.size+" из "+all.size,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable private fun OverviewPhaseDiagram(phase:Phase?){
    if(phase==null||phase==Phase.UNKNOWN)return
    val points=when(phase){
        Phase.UP->listOf(.85f,.64f,.72f,.45f,.55f,.25f,.33f,.08f)
        Phase.DOWN->listOf(.08f,.29f,.20f,.52f,.40f,.72f,.62f,.9f)
        Phase.RANGE->listOf(.55f,.19f,.82f,.25f,.76f,.18f,.73f,.46f)
        else->listOf(.2f,.65f,.42f,.8f,.56f,.32f,.68f,.48f)
    }
    Canvas(Modifier.fillMaxWidth().height(36.dp)){
        if(phase==Phase.RANGE){drawLine(CoreBorder,Offset(0f,0f),Offset(size.width,0f));drawLine(CoreBorder,Offset(0f,size.height),Offset(size.width,size.height))}
        points.zipWithNext().forEachIndexed{i,(a,b)->drawLine(CoreLightBlue,Offset(size.width*i/(points.size-1),size.height*a),Offset(size.width*(i+1)/(points.size-1),size.height*b),2.dp.toPx(),StrokeCap.Round)}
    }
    Text("Схема фазы, не график цены",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable private fun OverviewFlowMeter(label:String,value:Double?,fresh:Boolean){
    val v=(value?:0.0).coerceIn(-1.0,1.0)
    val tint=if(!fresh)Amber else if(v<0)Negative else Positive
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(label,style=MaterialTheme.typography.titleSmall);Text(value?.let{String.format(Locale.US,"%+.1f%%",v*100)}?:"—",style=MaterialTheme.typography.titleMedium,color=tint)}
    Canvas(Modifier.fillMaxWidth().height(10.dp)){
        drawRoundRect(CoreBorder,cornerRadius=androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
        val center=size.width/2;val end=center+(center*v).toFloat()
        if(value!=null)drawRoundRect(tint,Offset(minOf(center,end),0f),Size(abs(end-center),size.height),cornerRadius=androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
        drawLine(Color.White,Offset(center,0f),Offset(center,size.height),1.dp.toPx())
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Продавцы",color=Negative,style=MaterialTheme.typography.labelSmall);Text("0",style=MaterialTheme.typography.labelSmall);Text("Покупатели",color=Positive,style=MaterialTheme.typography.labelSmall)}
}
@Composable private fun OverviewLatency(m:FeedStatus,running:Boolean,now:Long){
    val h=overviewHealth(m,running,now)
    val wsAge=overviewAge(m.marketEventAge,m.sampledElapsedMs,now)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
        listOf(Triple("Сделки",overviewAge(m.tradeAge,m.sampledElapsedMs,now),h.trades),Triple("Стакан",overviewAge(m.depthAge,m.sampledElapsedMs,now),h.book),Triple("WS",wsAge,running&&FeedWatchdog.marketFresh(wsAge))).forEach{(label,age,ok)->
            OverviewTile(label,age?.let{it.toString()+" мс"}?:"—",Modifier.weight(1f),if(ok)Positive else Amber)
        }
    }
}
@Composable internal fun OverviewSystem(s:MonitorStatus,source:String,favorites:List<String>,markets:Map<String,FeedStatus>,now:Long,lastStop:String?,lastStopTime:Long,onToggle:()->Unit,onReturn:()->Unit){
    val checks=overviewChecks(favorites,markets,s.running,now)
    val passed=checks.count{favorites.isNotEmpty()&&it.second==favorites.size}
    TradingCard("Состояние наблюдения","timeline"){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Box(Modifier.size(92.dp),contentAlignment=Alignment.Center){
                Canvas(Modifier.fillMaxSize().padding(5.dp)){val stroke=7.dp.toPx();drawCircle(CoreBorder,style=Stroke(stroke));drawArc(if(passed==3)Positive else Amber,-90f,120f*passed,false,style=Stroke(stroke,cap=StrokeCap.Round))}
                Column(horizontalAlignment=Alignment.CenterHorizontally){Text("$passed/3",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold);Text("потока",style=MaterialTheme.typography.labelSmall)}
            }
            Column(Modifier.weight(1f)){
                Text(if(s.running)"Наблюдение активно" else if(s.busy)"Запуск" else "Система на паузе",style=MaterialTheme.typography.titleMedium,color=if(s.running)Positive else Amber)
                Text("Получение и обработка данных · "+source,style=MaterialTheme.typography.labelSmall)
            }
        }
        checks.forEach{(label,n)->Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){val ok=n==favorites.size&&favorites.isNotEmpty();OverviewDot(if(ok)Positive else Amber);Spacer(Modifier.width(7.dp));Text(label,Modifier.weight(1f));Text("$n/"+favorites.size,color=if(ok)Positive else Amber,style=MaterialTheme.typography.labelMedium)}}
        Text(s.detail,style=MaterialTheme.typography.labelSmall)
        if(s.running)OutlinedButton(onClick=onToggle,modifier=Modifier.fillMaxWidth()){Text("Остановить наблюдение",color=Negative)}
        else Button(onClick=onToggle,enabled=!s.busy,modifier=Modifier.fillMaxWidth()){Text("Запустить наблюдение")}
        Text("Остановка запрещает новые входы LIVE; активные циклы продолжают сопровождаться до завершения.",style=MaterialTheme.typography.labelSmall)
        Text("Android 15+: dataSync — до 6 часов за 24 ч в фоне. Авто LIVE после перезапуска выключено.",style=MaterialTheme.typography.labelSmall)
    }
    TradingCard("Подключение рынка · "+source,"layers"){
        favorites.forEach{asset->
            val m=markets[asset]?:FeedStatus(symbol=asset,environment=AccountEnvironment.valueOf(source))
            val h=overviewHealth(m,s.running,now)
            Column(Modifier.fillMaxWidth().background(OverviewInset,RoundedCornerShape(9.dp)).padding(10.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(asset,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.Bold);StatusPill(if(h.analysis&&h.book)"Синхронизирован" else "Ожидание",if(h.analysis&&h.book)Positive else Amber)}
                OverviewLatency(m,s.running,now)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Переподключений",style=MaterialTheme.typography.labelSmall);Text(m.reconnects.toString())}
                m.recoveryStatus?.let{Text(it,style=MaterialTheme.typography.labelSmall)}
                if(!h.analysis)m.retryDelayMs?.let{Text("Повтор через "+it/1000.0+" с",style=MaterialTheme.typography.labelSmall,color=Amber)}
            }
        }
    }
    TradingCard("События и восстановление","timeline"){
        val events=markets.values.filter{it.symbol in favorites&&it.lastError!=null}.sortedByDescending{it.lastErrorAt?:0}
        val fmt=java.text.SimpleDateFormat("dd.MM HH:mm:ss",Locale.getDefault())
        if(events.isEmpty()&&lastStop==null)Text("Нет сохранённых сведений о сбоях",style=MaterialTheme.typography.bodySmall)
        events.forEach{m->
            val h=overviewHealth(m,s.running,now)
            Row(verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                OverviewDot(if(h.analysis)Positive else Amber)
                Column(Modifier.weight(1f)){
                    Text(if(h.analysis)"Поток восстановлен · "+m.symbol else "Последний сбой · "+m.symbol,style=MaterialTheme.typography.titleSmall)
                    Text(source+" · "+(m.lastErrorAt?.let{fmt.format(java.util.Date(it))}?:"Время неизвестно"),style=MaterialTheme.typography.labelSmall)
                    Text(m.lastError.orEmpty(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(color=CoreBorder)
        }
        lastStop?.let{Text("Предыдущая остановка · фоновый сервис",style=MaterialTheme.typography.titleSmall);Text(if(lastStopTime>0)fmt.format(java.util.Date(lastStopTime)) else "Время неизвестно",style=MaterialTheme.typography.labelSmall);Text(it,style=MaterialTheme.typography.bodySmall)}
    }
    OutlinedButton(onClick=onReturn,modifier=Modifier.fillMaxWidth()){Text("‹  Вернуться к рынку")}
}
