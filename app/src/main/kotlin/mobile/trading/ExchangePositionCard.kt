package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(p.symbol,style=MaterialTheme.typography.titleLarge)
                StatusPill(p.side,if(p.side=="LONG")Positive else Negative)
            }
            Text(mode+" · "+(if(p.marginType.isBlank())"тип маржи не получен" else p.marginType)+" · "+(p.leverage.ifBlank{"—"})+"×",style=MaterialTheme.typography.labelMedium)
            if(stale)Text("Снимок устарел · требуется обновление",color=Amber,style=MaterialTheme.typography.bodySmall)
            if(mode=="LIVE"&&liveCycle!=null)Text("Связанный цикл LIVE · "+liveCycle.phase.name+" · плечо плана "+liveCycle.plan.leverage+"×",style=MaterialTheme.typography.labelSmall)
            if(mode=="DEMO")Text(if(owner!=null)"Связанный цикл · "+owner.optString("phase") else "Связь с прогнозом не подтверждена",color=if(owner!=null&&!stale)Positive else Amber,style=MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                MetricTile("Маржа позиции, USDT",displayDecimal(decimal(p.initialMargin)),Modifier.weight(1f))
                MetricTile("P&L, USDT",displayDecimal(decimal(p.pnl)),Modifier.weight(1f))
            }
            PositionLine("Номинал остатка по входу",displayDecimal(ExchangePositionMath.entryNotional(p.amount,p.entry))+" USDT")
            PositionLine("Номинал по mark",displayDecimal(decimal(p.notional)?.abs())+" USDT")
            PositionLine("Исходный объём",displayDecimal(actualInitial,12)+" "+asset)
            PositionLine("Исходный номинал",displayDecimal(initialNotional)+" USDT")
            PositionLine("Открытый остаток",displayDecimal(qty,12)+" "+asset)
            PositionLine("Цена входа",displayDecimal(entry,5))
            PositionLine("Mark price",displayDecimal(decimal(p.mark),5))
            var clock by remember{mutableLongStateOf(android.os.SystemClock.elapsedRealtime())}
            LaunchedEffect(Unit){while(true){kotlinx.coroutines.delay(500);clock=android.os.SystemClock.elapsedRealtime()}}
            val now=maxOf(clock,android.os.SystemClock.elapsedRealtime())
            val ws=streamQuote?.takeIf{it.fresh(now)}
            val quote=ws?.quote?:p.top
            val age=ws?.ageMs?:p.topAgeMs
            val elapsed=ws?.sampledElapsed?:p.topSampleElapsed
            val quoteFresh=quote!=null&&age!=null&&elapsed!=null&&now-elapsed in 0..(5000L-age)
            HorizontalDivider()
            Text("Стакан "+mode+" · BID / ASK · "+if(ws!=null)"WS" else "REST",style=MaterialTheme.typography.titleSmall)
            if(quote!=null){
                PositionLine("BID · продажа",displayDecimal(quote.bid,8)+" USDT")
                PositionLine("Объём BID",displayDecimal(quote.bidQty,12)+" "+asset)
                PositionLine("ASK · покупка",displayDecimal(quote.ask,8)+" USDT")
                PositionLine("Объём ASK",displayDecimal(quote.askQty,12)+" "+asset)
                PositionLine("Спред",displayDecimal(quote.spread,8)+" USDT")
                if(quoteFresh){
                    val long=p.side=="LONG"
                    PositionLine("Ориентир выхода "+if(long)"BID" else "ASK",displayDecimal(quote.exitPrice(long),8)+" USDT")
                    if(qty>quote.exitQty(long))Text("Объём позиции больше видимого объёма лучшей цены.",color=Amber,style=MaterialTheme.typography.labelSmall)
                }else Text("Снимок стакана устарел",color=Amber,style=MaterialTheme.typography.labelSmall)
            }else Text("Свежий стакан "+mode+" не подтверждён",color=Amber,style=MaterialTheme.typography.bodySmall)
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
            if(mode=="DEMO"&&owner==null)Text("Непривязанная позиция только наблюдается. Новые автоматические входы блокируются до сверки.",color=Amber,style=MaterialTheme.typography.bodySmall)
        }
    }
}
