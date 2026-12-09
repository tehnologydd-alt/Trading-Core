package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import core.ExchangePositionMath
import java.math.BigDecimal
import java.math.RoundingMode
import org.json.JSONObject

private fun displayDecimal(v:BigDecimal?,scale:Int=2):String {
    if(v==null)return "—"
    val rounded=v.setScale(scale,RoundingMode.HALF_UP).stripTrailingZeros()
    return if(rounded.signum()==0&&v.signum()!=0)v.stripTrailingZeros().toPlainString() else rounded.toPlainString()
}
private fun decimal(v:String?)=v?.toBigDecimalOrNull()
@Composable private fun PositionLine(label:String,value:String){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text(label,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,style=MaterialTheme.typography.bodyMedium)
    }
}
@Composable internal fun ExchangePositionCard(p:DemoPosition,s:DemoSnapshot,mode:String,owner:JSONObject?,stale:Boolean,streamQuote:core.TimedTopQuote?=null,liveCycle:core.LiveCycleState?=null){
    var expanded by remember(p.symbol,p.positionSide){mutableStateOf(false)}
    val qty=decimal(p.amount)?.abs()?:BigDecimal.ZERO
    val asset=p.symbol.removeSuffix("USDT")
    val entry=decimal(p.entry)
    val actualInitial=liveCycle?.filled?.takeIf{it.signum()>0}?:owner?.optString("filled")?.toBigDecimalOrNull()?.takeIf{it.signum()>0}
    val actualAvg=liveCycle?.average?:owner?.optString("avgPrice")?.toBigDecimalOrNull()?.takeIf{it.signum()>0}
    val estimateFee=liveCycle?.plan?.fee?:owner?.optString("feeRate")?.toBigDecimalOrNull()?.takeIf{it.signum()>=0}
    val initialNotional=if(actualInitial!=null&&actualAvg!=null)actualInitial*actualAvg else null
    val opposite=if(p.side=="LONG")"SELL" else "BUY"
    fun same(o:DemoOrder)=o.symbol==p.symbol&&o.side==opposite&&o.positionSide==p.positionSide
    // One-way opposite-side orders are confirmed exits only when reduceOnly or closePosition.
    fun exit(o:DemoOrder)=same(o)&&(o.reduceOnly||o.closePosition||p.positionSide in setOf("LONG","SHORT"))
    val ordinary=s.orders.filter(::exit)
    val conditional=s.conditionalOrders?.filter(::exit)
    val stopTypes=setOf("STOP","STOP_MARKET","TRAILING_STOP_MARKET")
    val targetTypes=setOf("TAKE_PROFIT","TAKE_PROFIT_MARKET")
    val stops=(ordinary+conditional.orEmpty()).filter{it.type in stopTypes}
    val goals=(ordinary+conditional.orEmpty()).filter{it.type=="LIMIT"||it.type in targetTypes}.sortedBy{
        val price=decimal(it.price)?:BigDecimal.ZERO
        if(p.side=="LONG")price else price.negate()
    }
    fun remainder(o:DemoOrder):BigDecimal?=if(o.closePosition)qty else ExchangePositionMath.remaining(o.quantity,o.executed)
        ?: if(o.conditional&&o.status=="NEW")decimal(o.quantity)?.takeIf{it.signum()>0}else null
    fun allocation(o:DemoOrder):String {
        val q=remainder(o)
        val share=q?.let{ExchangePositionMath.share(it,qty)}
        return displayDecimal(q,12)+" "+asset+" · "+displayDecimal(share)+"%"+if(o.closePosition)" · весь остаток" else ""
    }
    fun goalLabel(o:DemoOrder):String{
        if(liveCycle!=null){
            val i=(0 until liveCycle.allocation.size).firstOrNull{liveCycle.child("t"+it)==o.clientId}
            if(i!=null)return "TP"+(i+1)
        }
        val base=owner?.optString("base").orEmpty()
        val plan=owner?.optJSONArray("plan")
        if(base.isNotBlank()&&o.clientId.startsWith(base+"-t")){
            val i=o.clientId.substringAfterLast("-t").toIntOrNull()
            if(i!=null&&i in 0..2){
                val target=plan?.optJSONObject(i)?.optString("p")?.toBigDecimalOrNull()
                val original=owner?.optJSONArray("targets")
                val index=(0 until (original?.length()?:0)).firstOrNull{k->target!=null&&original?.optString(k)?.toBigDecimalOrNull()?.compareTo(target)==0}
                if(index!=null)return "TP"+(index+1)
            }
        }
        return if(o.type=="LIMIT")"Лимитный выход" else "TP"
    }
    @Composable fun ExitRow(label:String,o:DemoOrder,isStop:Boolean){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(label,color=if(isStop)Negative else Positive,style=MaterialTheme.typography.titleSmall)
            Text(displayDecimal(decimal(o.price),5)+" USDT",style=MaterialTheme.typography.titleSmall)
        }
        Text(allocation(o),style=MaterialTheme.typography.bodySmall)
        val fraction=remainder(o)?.let{if(qty.signum()>0)it.divide(qty,8,RoundingMode.HALF_UP).toDouble() else null}
        fraction?.let{TradingBar(it,if(isStop)Negative else Positive)}
        val q=remainder(o);val px=decimal(o.price)
        val gross=if(q!=null&&px!=null&&entry!=null&&q<=qty)ExchangePositionMath.grossAtExit(p.side=="LONG",entry,px,q)else null
        if(gross!=null){
            val rate=estimateFee
            if(rate!=null&&q!=null&&px!=null&&entry!=null){
                val net=gross-(entry+px)*q*rate
                Text("Чистый P&L этой части ≈ "+displayDecimal(net,6)+" USDT",color=if(net.signum()>=0)Positive else Negative,style=MaterialTheme.typography.bodySmall)
                Text("Оценка с долей комиссии входа и выхода, без funding/проскальзывания",style=MaterialTheme.typography.labelSmall)
            }else Text("P&L при исполнении по уровню: "+displayDecimal(gross)+" USDT · до расходов",style=MaterialTheme.typography.labelSmall)
        }
        Text("ID "+o.id+" · "+o.status,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(p.symbol,style=MaterialTheme.typography.titleLarge)
                StatusPill(p.side,if(p.side=="LONG")Positive else Negative)
            }
            Text(mode+" · "+(if(p.marginType.isBlank())"тип маржи не получен" else p.marginType)+" · "+(p.leverage.ifBlank{"—"})+"×",style=MaterialTheme.typography.labelMedium)
            Text(if(stale)"Снимок устарел · требуется обновление" else "Снимок счёта получен",color=if(stale)Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(mode=="LIVE"&&liveCycle!=null)Text("Связанный цикл LIVE · "+liveCycle.phase.name+" · плечо плана "+liveCycle.plan.leverage+"×",style=MaterialTheme.typography.labelSmall)
            if(mode=="DEMO")Text(if(owner!=null)"Связанный цикл · "+owner.optString("phase") else "Связь с прогнозом не подтверждена",color=if(owner!=null&&!stale)Positive else Amber,style=MaterialTheme.typography.labelSmall)
            Text("Плавающий результат",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text(tradeSigned(p.pnl.toDoubleOrNull()),style=MaterialTheme.typography.headlineMedium,color=if(stale)Amber else p.pnl.toDoubleOrNull()?.let{statTint(it)}?:MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TradingValue("Цена входа",displayDecimal(entry,8),Modifier.weight(1f))
                TradingValue("Mark price",displayDecimal(decimal(p.mark),8),Modifier.weight(1f))
            }
            var clock by remember{mutableLongStateOf(android.os.SystemClock.elapsedRealtime())}
            LaunchedEffect(Unit){while(true){kotlinx.coroutines.delay(500);clock=android.os.SystemClock.elapsedRealtime()}}
            val now=maxOf(clock,android.os.SystemClock.elapsedRealtime())
            val ws=streamQuote?.takeIf{it.fresh(now)}
            val restFresh=p.top!=null&&p.topAgeMs!=null&&p.topSampleElapsed!=null&&now-p.topSampleElapsed in 0..(5000L-p.topAgeMs)
            val candidate=if(ws!=null)ws.quote to "WS" else if(restFresh) p.top?.let{it to "REST"} else null
            val shown=retainedDisplay(candidate,mode,p.symbol,p.positionSide,p.side,p.entry)
            val quote=(shown.value?:p.top?.let{it to "REST"})?.first
            val source=(shown.value?.second?:if(p.top!=null)"REST" else "—")
            val quoteFresh=shown.fresh
            HorizontalDivider()
            Text("Стакан "+mode+" · BID / ASK · "+source,style=MaterialTheme.typography.titleSmall)
            Text(if(quoteFresh)"Котировка актуальна" else if(quote!=null)"Последний стакан · устарел" else "Ожидаем стакан",color=if(quoteFresh)Positive else Amber,style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TradingValue("BID",quote?.let{displayDecimal(it.bid,8)}?:"—",Modifier.weight(1f))
                TradingValue("ASK",quote?.let{displayDecimal(it.ask,8)}?:"—",Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TradingValue("Маржа",displayDecimal(decimal(p.initialMargin))+" $",Modifier.weight(1f))
                TradingValue("Защитный SL",if(stops.size==1)displayDecimal(decimal(stops.single().price),8) else if(stops.isEmpty())"Не подтверждён" else "Несколько",Modifier.weight(1f),if(stale||stops.isEmpty())Amber else Negative)
            }
            Text("Открытых целей: "+goals.size+" · защитных ордеров: "+stops.size,style=MaterialTheme.typography.labelMedium)
            Text("Движение по торговому плану",style=MaterialTheme.typography.titleSmall)
            if(stale)Text("Состояние защиты требует обновления",color=Amber,style=MaterialTheme.typography.labelSmall)
            else Text(if(liveCycle!=null||owner!=null)"Связанный цикл подтверждён; исполнение целей — по сверке ордеров" else "Связь с планом не подтверждена",color=if(liveCycle!=null||owner!=null)Positive else Amber,style=MaterialTheme.typography.labelSmall)
            OutlinedButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth()){Text(if(expanded)"Скрыть подробности" else "Распределение TP и исполнение  ›")}
            if(expanded){
            PositionLine("Номинал остатка по входу",displayDecimal(ExchangePositionMath.entryNotional(p.amount,p.entry))+" USDT")
            PositionLine("Номинал по mark",displayDecimal(decimal(p.notional)?.abs())+" USDT")
            PositionLine("Исходный объём",displayDecimal(actualInitial,12)+" "+asset)
            PositionLine("Исходный номинал",displayDecimal(initialNotional)+" USDT")
            PositionLine("Открытый остаток",displayDecimal(qty,12)+" "+asset)
            PositionLine("Объём BID",quote?.let{displayDecimal(it.bidQty,12)+" "+asset}?:"—")
            PositionLine("Объём ASK",quote?.let{displayDecimal(it.askQty,12)+" "+asset}?:"—")
            PositionLine("Спред",quote?.let{displayDecimal(it.spread,8)+" USDT"}?:"—")
            val long=p.side=="LONG"
            PositionLine("Ориентир выхода "+if(long)"BID" else "ASK",quote?.let{displayDecimal(it.exitPrice(long),8)+" USDT"}?:"—")
            Text(if(!quoteFresh)"Ориентир не актуален" else if(quote!=null&&qty>quote.exitQty(long))"Недостаточная глубина лучшей цены" else "Видимая глубина получена",color=if(!quoteFresh||quote!=null&&qty>quote.exitQty(long))Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text("Котировки не подтверждают исполнения. Статусы ордеров проверяются отдельно.",style=MaterialTheme.typography.labelSmall)
            PositionLine("Безубыток Binance",displayDecimal(decimal(p.breakEven),5))
            if(p.marginType.equals("ISOLATED",true))PositionLine("Изолированный кошелёк",displayDecimal(decimal(p.isolatedWallet))+" USDT")
            PositionLine("Ликвидация",displayDecimal(decimal(p.liquidation),5))
            HorizontalDivider()
            Text("Распределение выходов",style=MaterialTheme.typography.titleMedium)
            owner?.optJSONArray("plan")?.let{Text("Подтверждённый план · "+it.length()+" TP",style=MaterialTheme.typography.bodySmall)}
            if(goals.isEmpty())Text("Открытые цели не подтверждены",style=MaterialTheme.typography.bodySmall,color=Amber)
            goals.forEach{o->ExitRow(goalLabel(o),o,false)}
            val quantities=goals.map(::remainder)
            if(goals.isNotEmpty()&&quantities.all{it!=null}){
                val total=quantities.filterNotNull().sumOf{it}
                val percent=ExchangePositionMath.share(total,qty)
                PositionLine("Сумма объёмов целей",displayDecimal(total,12)+" "+asset+" · "+displayDecimal(percent)+"%")
                if(total>qty)Text("Объёмы целей перекрываются; не суммировать как гарантированное закрытие.",color=Amber,style=MaterialTheme.typography.labelSmall)
            }
            HorizontalDivider()
            Text("Защитные ордера",style=MaterialTheme.typography.titleMedium)
            if(s.conditionalOrders==null)Text("Условные ордера не проверены",color=Amber,style=MaterialTheme.typography.bodySmall)
            if(stops.isEmpty())Text("SL не подтверждён в снимке",color=Amber,style=MaterialTheme.typography.bodySmall)
            stops.forEach{o->ExitRow(if(o.type=="TRAILING_STOP_MARKET")"Trailing SL" else "SL",o,true)}
            Text("Доля от текущего остатка. Стоп и цели — альтернативные выходы; их проценты не складываются. P&L по уровням — оценка на текущий остаток, не фактический итог всей сделки.",style=MaterialTheme.typography.labelSmall)
            }
            if(mode=="DEMO"&&owner==null)Text("Непривязанная позиция только наблюдается. Новые автоматические входы блокируются до сверки.",color=Amber,style=MaterialTheme.typography.bodySmall)
        }
    }
}
