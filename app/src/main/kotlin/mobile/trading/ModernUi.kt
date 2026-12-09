package mobile.trading

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import core.*
import kotlin.math.abs
import kotlin.math.max

internal val Positive=Color(0xFF42D6A0)
internal val Negative=Color(0xFFFF7082)
internal val Amber=Color(0xFFFFCA70)

internal fun setupLabel(s:Setup)=when(s){
    Setup.CONTINUATION->"По тренду"; Setup.REVERSAL->"Разворот"; Setup.BREAKOUT->"Пробой"; Setup.RANGE_BOUNCE->"Диапазон"
}
private fun phaseLabel(p:Phase?)=when(p){
    Phase.UP->"Восходящая"; Phase.DOWN->"Нисходящая"; Phase.RANGE->"Боковая"; Phase.TRANSITION->"Переходная"; else->"Не определена"
}
private fun reasonLabel(reason:String)=when(reason){
    "INSUFFICIENT_HISTORY"->"Недостаточно истории"
    "STALE_OR_GAPPED_CANDLES"->"Свечи устарели или есть пропуск"
    "STALE_OR_MISSING_FLOW"->"Нет актуального потока"
    "NO_CONFIRMED_SETUP"->"Нет подтверждённого сигнала"
    "CANDIDATES"->"Найдены кандидаты"
    ""->"Ожидание данных"
    else->reason
}
@Composable internal fun SectionHeading(title:String,detail:String){
    CoreListSection(title,detail,glyph="layers")
}
@Composable internal fun StatusPill(label:String,color:Color){
    Text(label,modifier=Modifier.background(color.copy(alpha=0.13f),RoundedCornerShape(8.dp)).padding(horizontal=8.dp,vertical=5.dp),color=color,style=MaterialTheme.typography.labelSmall)
}
@Composable internal fun MetricTile(label:String,value:String,modifier:Modifier=Modifier){TradeMetric(label,value,modifier)}
@Composable internal fun NavGlyph(index:Int,selected:Boolean){
    val ink=if(selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(24.dp)){
        fun l(a:Float,b:Float,c:Float,d:Float)=drawLine(ink,Offset(a*size.width,b*size.height),Offset(c*size.width,d*size.height),strokeWidth=1.8.dp.toPx(),cap=StrokeCap.Round)
        when(index){
            0->{for(x in listOf(.16f,.56f))for(y in listOf(.16f,.56f)){l(x,y,x+.28f,y);l(x+.28f,y,x+.28f,y+.28f);l(x+.28f,y+.28f,x,y+.28f);l(x,y+.28f,x,y)}}
            1->{drawCircle(ink,radius=size.width*.36f,style=androidx.compose.ui.graphics.drawscope.Stroke(1.8.dp.toPx()));drawCircle(ink,radius=size.width*.12f,style=androidx.compose.ui.graphics.drawscope.Stroke(1.8.dp.toPx()));l(.5f,.5f,.84f,.16f)}
            2->{l(.25f,.18f,.25f,.82f);l(.14f,.30f,.25f,.18f);l(.36f,.30f,.25f,.18f);l(.75f,.18f,.75f,.82f);l(.64f,.70f,.75f,.82f);l(.86f,.70f,.75f,.82f)}
            else->{l(.18f,.20f,.82f,.20f);l(.18f,.50f,.82f,.50f);l(.18f,.80f,.82f,.80f)}
        }
    }
}
@Composable internal fun MarketDashboard(m:FeedStatus,runtime:TradingRuntime,quoteClock:Long){
    val monitor=runtime.status.collectAsState().value
    val context=androidx.compose.ui.platform.LocalContext.current
    val sampleAge=m.sampledElapsedMs?.let{(quoteClock-it).coerceAtLeast(0)}
    val tradePrice=m.price?.takeIf{monitor.running&&sampleAge!=null&&m.tradeAge!=null&&FeedWatchdog.tradeFresh(m.tradeAge+sampleAge)}
    val quoteBook=m.executionBook?.takeIf{monitor.running&&sampleAge!=null&&m.depthAge!=null&&m.depthAge+sampleAge in 0L..1000L}
    val online=monitor.running&&m.flow!=null&&tradePrice!=null
    val shownPrice=retainedDisplay(tradePrice,m.environment,m.symbol)
    val shownBook=retainedDisplay(quoteBook,m.environment,m.symbol)
    val shownCandles=retainedDisplay(m.candles.takeIf{it.isNotEmpty()},m.environment,m.symbol)
    val shownFlow=retainedDisplay(m.flow.takeIf{online},m.environment,m.symbol)
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Column(Modifier.weight(1f)){Text(m.symbol,style=MaterialTheme.typography.titleLarge);Text("Binance Futures · "+m.environment.name+" · M1",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                StatusPill(if(online)"Поток активен" else "Прогнозы на паузе",if(online)Positive else Amber)
            }
            if(!monitor.running){
                Text(monitor.detail,color=Amber,style=MaterialTheme.typography.bodySmall)
                if(!monitor.busy)Button(onClick={context.monitorActivity()?.let{runtime.startIfIdle(it)}}){Text("Возобновить получение цен")}
            }
            Text(shownPrice.value?.let{price(it)+" USDT"}?:"—",style=MaterialTheme.typography.headlineMedium,color=if(shownPrice.fresh)MaterialTheme.colorScheme.onSurface else Amber)
            Text(if(shownPrice.fresh)"Цена актуальна" else if(shownPrice.value!=null)"Последняя известная цена" else "Ожидаем цену",style=MaterialTheme.typography.labelSmall,color=if(shownPrice.fresh)Positive else Amber)
            val b=shownBook.value
            Text(if(b!=null)"BID "+price(b.bids.first().price)+" · ASK "+price(b.asks.first().price) else "BID — · ASK —",style=MaterialTheme.typography.labelMedium,color=if(shownBook.fresh)MaterialTheme.colorScheme.onSurfaceVariant else Amber,maxLines=1,overflow=TextOverflow.Ellipsis)
            val candles=shownCandles.value
            if(candles!=null)CandleChart(candles) else Box(Modifier.fillMaxWidth().height(150.dp),contentAlignment=Alignment.Center){Text("Ожидаем свечи",style=MaterialTheme.typography.bodySmall)}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Закрытые свечи · "+(candles?.size?:0),style=MaterialTheme.typography.labelSmall);Text("M1",style=MaterialTheme.typography.labelSmall)}
            HorizontalDivider(color=MaterialTheme.colorScheme.outline.copy(alpha=.35f))
            Text("Рыночная фаза · ${phaseLabel(m.phase)}",style=MaterialTheme.typography.titleSmall)
            Text(reasonLabel(m.reason),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            val flow=shownFlow.value
            if(flow!=null){FlowMeter("Дисбаланс стакана",flow.imbalance,shownFlow.fresh);FlowMeter("Дельта сделок",flow.tradeDelta,shownFlow.fresh)}
            else {FlowMeter("Дисбаланс стакана",null,false);FlowMeter("Дельта сделок",null,false)}
            Text(if(shownFlow.fresh)"Поток актуален" else "Поток ожидает обновления",style=MaterialTheme.typography.labelSmall,color=if(shownFlow.fresh)Positive else Amber)
            Text("Сделки: ${m.tradeAge?.let{it.toString()+" мс"}?:"нет"} · стакан: ${m.depthAge?.let{it.toString()+" мс"}?:"нет"}",style=MaterialTheme.typography.labelSmall)
            Text("Рыночный WS: ${m.marketEventAge?.let{it.toString()+" мс"}?:"нет"}",style=MaterialTheme.typography.labelSmall)
            m.recoveryStatus?.let{Text(it,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            Text("Переподключений: ${m.reconnects}",style=MaterialTheme.typography.labelSmall)
            m.lastError?.let{reason->
                val time=m.lastErrorAt?.let{java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.getDefault()).format(java.util.Date(it))}
                Text(if(online)"Соединение восстановлено"+(time?.let{" · сбой в "+it}?:"") else "Последний сбой"+(time?.let{" · "+it}?:""),style=MaterialTheme.typography.labelSmall,color=if(online)Positive else Amber)
                Text(reason,style=MaterialTheme.typography.labelSmall,color=if(online)MaterialTheme.colorScheme.onSurfaceVariant else Amber)
                if(!online&&m.retryDelayMs!=null)Text("Интервал повторной попытки: "+m.retryDelayMs/1000.0+" с",style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
@Composable private fun CandleChart(candles:List<Candle>){
    val grid=MaterialTheme.colorScheme.outline.copy(alpha=.35f)
    val hi=candles.maxOf{it.high};val lo=candles.minOf{it.low};val span=(hi-lo).coerceAtLeast(hi*0.00001)
    Canvas(Modifier.fillMaxWidth().height(150.dp)){
        val gap=size.height*.08f
        fun y(p:Double)=gap+(size.height-2*gap)*(1-((p-lo)/span).toFloat())
        for(i in 0..4){val py=gap+(size.height-2*gap)*i/4;drawLine(grid,Offset(0f,py),Offset(size.width,py))}
        val cell=size.width/candles.size
        candles.forEachIndexed{i,c->
            val x=cell*(i+.5f);val ink=if(c.close>=c.open)Positive else Negative
            drawLine(ink,Offset(x,y(c.high)),Offset(x,y(c.low)),strokeWidth=1.dp.toPx())
            val top=minOf(y(c.open),y(c.close));val h=abs(y(c.close)-y(c.open)).coerceAtLeast(1.dp.toPx())
            drawRect(ink,Offset(x-cell*.29f,top),Size((cell*.58f).coerceAtLeast(.7f),h))
        }
    }
}
@Composable private fun FlowMeter(label:String,value:Double?,fresh:Boolean=true){
    val v=(value?:0.0).coerceIn(-1.0,1.0)
    val color=if(!fresh)Amber else if(v>=0)Positive else Negative
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(label,style=MaterialTheme.typography.labelMedium);Text(if(value==null)"—" else String.format(java.util.Locale.US,"%+.1f%%",v*100),color=color,style=MaterialTheme.typography.labelMedium)}
    val rail=MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(6.dp)){
        drawRect(rail);val center=size.width/2;val end=center+(center*v).toFloat()
        drawRect(color,Offset(minOf(center,end),0f),Size(abs(end-center),size.height))
        drawLine(Color.Gray,Offset(center,0f),Offset(center,size.height),strokeWidth=1.dp.toPx())
    }
}
@Composable internal fun AccountDashboard(a:PaperAccount?,enabled:Boolean?){
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){Text("Виртуальный счёт",style=MaterialTheme.typography.titleMedium);StatusPill(if(enabled==true)"Автовход вкл." else if(enabled==false)"Автовход выкл." else "Загрузка",if(enabled==true)Positive else MaterialTheme.colorScheme.onSurfaceVariant)}
            Text(a?.let{String.format(java.util.Locale.US,"%.2f USDT",it.balance)}?:"—",style=MaterialTheme.typography.headlineMedium)
            a?.let { Text("Счёт №${it.sessionId} · старт ${price(it.initialBalance)} · пополнения ${price(it.deposits)} USDT",style=MaterialTheme.typography.labelSmall) }
            Text("Учтённый баланс · без плавающего P&L",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                MetricTile("Доступно",a?.let{price(it.available)}?:"—",Modifier.weight(1f))
                MetricTile("Маржа",a?.let{price(it.reserved)}?:"—",Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                MetricTile("Открыто",a?.open?.toString()?:"—",Modifier.weight(1f))
                MetricTile("Закрыто",a?.closed?.toString()?:"—",Modifier.weight(1f))
                MetricTile("Комиссии",a?.let{price(it.fees)}?:"—",Modifier.weight(1f))
            }
        }
    }
}
@Composable internal fun TargetProgress(hits:Int){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
        for(i in 1..3){
            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
                Box(Modifier.fillMaxWidth().height(6.dp).background(if(hits>=i)Positive else MaterialTheme.colorScheme.surfaceVariant,RoundedCornerShape(3.dp)))
                Text("TP$i"+if(hits>=i)" ✓" else "",color=if(hits>=i)Positive else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
private fun quantityText(value:Double):String = java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
private fun moneyText(value:Double):String=String.format(java.util.Locale.US,"%.2f",value)
/** Cache only in this composition. Never pass a retained quote to an executor. */
@Composable internal fun <T:Any> retainedDisplay(current:T?,vararg identity:Any?):DisplayObservation<T>{
    var last by remember(*identity){mutableStateOf<T?>(null)}
    val observation=displayObservation(last,current)
    SideEffect{if(current!=null&&last!=current)last=current}
    return observation
}
@Composable internal fun PositionTile(p:PaperPosition,f:TrackedForecast?=null,quote:Double?=null){
    val asset=p.asset.removeSuffix("USDT")
    val shownQuote=retainedDisplay(quote,p.id,p.remaining,p.status)
    val valuation=retainedDisplay(p.valuation(quote),p.id,p.remaining,p.realized,p.feeRate,p.entry,p.side,p.status)
    val v=valuation.value
    val activeStop=f?.candidate?.let{virtualProtectiveStop(p,it)}
    var expanded by remember(p.id){mutableStateOf(false)}
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Text(p.asset,style=MaterialTheme.typography.titleLarge);Text(if(p.status==PaperStatus.UNVERIFIED)"Остаток требует исполнения / сверки" else "Открыта · Virtual",style=MaterialTheme.typography.labelMedium,color=if(p.status==PaperStatus.UNVERIFIED)Amber else Positive)}
                StatusPill(p.side.name,if(p.side==Side.LONG)Positive else Negative)
            }
            Text("Плавающий результат",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text(tradeSigned(v?.floatingGross),style=MaterialTheme.typography.headlineMedium,color=if(!valuation.fresh||v==null)Amber else statTint(v.floatingGross))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                MetricTile("Вход · USDT",price(p.entry),Modifier.weight(1f))
                MetricTile("Текущая · USDT",shownQuote.value?.let(::price)?:"—",Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TradingValue("Плечо",p.leverage.toString()+"×",Modifier.weight(1f))
                TradingValue("Маржа",tradeMoney(p.margin)+" $",Modifier.weight(1f))
            }
            Text("Движение по торговому плану",style=MaterialTheme.typography.labelMedium)
            PositionPlanTrack(p.hits,p.targetCount,p.stopStage)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TradingValue("Защитный SL",activeStop?.let(::price)?:"—",Modifier.weight(1f),Negative)
                TradingValue("Стадия защиты",when{p.stopStage>=2->"SL на TP1";p.stopStage>=1->"Безубыток";else->"Исходный SL"},Modifier.weight(1f))
            }
            Text(when{p.status!=PaperStatus.OPEN->"Позиция требует сверки";valuation.fresh->"Котировка актуальна";v!=null->"Последняя оценка · устарела";else->"Ожидаем котировку"},color=if(valuation.fresh)Positive else Amber,style=MaterialTheme.typography.labelSmall)
            OutlinedButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth()){Text(if(expanded)"Скрыть подробности" else "Распределение TP и исполнение  ›")}
            if(expanded){
            Text("Объём при открытии: ${quantityText(p.quantity)} $asset",style=MaterialTheme.typography.bodyMedium)
            Text("Открытый объём: ${quantityText(p.remaining)} $asset",style=MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                MetricTile("Номинал при входе",moneyText(p.quantity*p.entry)+" USDT",Modifier.weight(1f))
                MetricTile("Текущий номинал",v?.let{moneyText(it.marketNotional)+" USDT"}?:"—",Modifier.weight(1f))
            }
            Text("Плечо ${p.leverage}× · остаточная маржа ${moneyText(p.margin)} USDT",style=MaterialTheme.typography.labelMedium)
            HorizontalDivider()
            Text(when{p.status!=PaperStatus.OPEN->"Позиция требует сверки";valuation.fresh->"Котировка актуальна";v!=null->"Последняя оценка · данные устарели";shownQuote.value!=null->"Последняя цена · оценка недоступна";else->"Ожидаем котировку"},color=if(valuation.fresh)Positive else Amber,style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text("Плавающий P&L: "+(v?.let{moneyText(it.floatingGross)+" USDT"}?:"—"),color=if(!valuation.fresh||v==null)Amber else if(v.floatingGross>=0)Positive else Negative,style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text("Чистый результат: "+(v?.let{moneyText(it.estimatedTotalNet)+" USDT"}?:"—"),color=if(!valuation.fresh||v==null)Amber else if(v.estimatedTotalNet>=0)Positive else Negative,style=MaterialTheme.typography.bodyMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(if(BookExecution.usesBook(p.id))"Оценка по глубине BID/ASK, с модельными комиссиями." else "Оценка по последней сделке, с комиссиями.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,minLines=2,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text("Реализованный P&L: ${moneyText(p.realized)} USDT",color=if(p.realized>=0)Positive else Negative,style=MaterialTheme.typography.bodyMedium)
            Text("Уплаченные комиссии: ${moneyText(p.fees)} USDT",style=MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Уровни позиции",style=MaterialTheme.typography.titleMedium)
            if(f!=null){
                f.candidate.targets.forEachIndexed{i,tp->
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                        Text("TP${i+1}",color=if(p.hits>i)Positive else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(price(tp)+" USDT")
                        val planned=p.targetQuantity(i)
                        val filled=if(BookExecution.usesBook(p.id))BookExecution.trancheFilled(p,i)else if(p.hits>i)planned else 0.0
                        Column(horizontalAlignment=Alignment.End){
                            Text(when{planned<=0->"Не выставлен";p.hits>i->"Выполнен";filled>p.quantity*1e-10->"Частично";else->"Ожидает"},style=MaterialTheme.typography.labelSmall,color=if(planned>0&&p.hits>i)Positive else if(filled>p.quantity*1e-10)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
                            if(planned>0)Text(quantityText(filled)+" / "+quantityText(planned)+" "+asset,style=MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                activeStop?.let{Text("SL: ${price(it)} USDT",color=Negative,style=MaterialTheme.typography.titleSmall)}
            }else Text("Уровни прогноза недоступны",color=Amber,style=MaterialTheme.typography.bodySmall)
            if(f!=null&&p.status==PaperStatus.OPEN){
                val selected=f.candidate.targets.mapIndexedNotNull{i,t->p.targetQuantity(i).takeIf{it>0}?.let{Triple(i,t,it)}}
                if(selected.isNotEmpty())TradeEstimatePanel(p.side==Side.LONG,java.math.BigDecimal.valueOf(p.entry),java.math.BigDecimal.valueOf(f.candidate.invalidation),selected.map{java.math.BigDecimal.valueOf(it.third)},selected.map{java.math.BigDecimal.valueOf(it.second)},java.math.BigDecimal.valueOf(p.feeRate),selected.map{"TP"+(it.first+1)})
            }
            Text("Исполнено целей: "+p.hits+" / "+p.targetCount,style=MaterialTheme.typography.labelMedium)
            Text(when{p.stopStage>=2->"Ступенчатый SL · уровень TP1";p.stopStage>=1->"Ступенчатый SL · безубыток";else->"Исходный SL · после TP1 безубыток"},style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(p.leverage>1) Text("Модельная ликвидация: ${price(modelLiquidationPrice(p.entry,p.leverage,p.side,p.feeRate))} USDT",style=MaterialTheme.typography.bodySmall,color=Amber)
            }
        }
    }
}
