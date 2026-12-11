package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import core.*
import java.math.BigDecimal
import org.json.JSONObject

@Composable internal fun ForecastExecutionPanel(info:ForecastExecution?,now:Long,f:TrackedForecast,liveRules:VirtualSymbolRules?=null,demoRules:VirtualSymbolRules?=null,selectedMode:String?=null){
    val candidate=f.candidate
    val entryAudit=VirtualEntryWindow.visibleResult(f,info?.virtualEntry,now)
    val asset=candidate.key.asset.removeSuffix("USDT")
    var expanded by remember{mutableStateOf(false)}
    val p=info?.paper
    val s=info?.demo
    val phase=s?.optString("phase").orEmpty()
    val filled=s?.optString("filled")?.toBigDecimalOrNull()
    val verifiedFlat=s?.optLong("flatConfirmedAt",0)?.let{it>0}==true
    val checkedAt=s?.optLong("positionCheckedAt",0)?:0
    val fresh=checkedAt>0&&now-checkedAt in 0..30_000
    val remaining=s?.optString("remaining")?.toBigDecimalOrNull()
    val open=fresh&&remaining?.signum()==1
    val settlement=info?.settlement
    val settled=settlement?.optString("status")=="VERIFIED"
    val net=settlement?.optString("net")?.toBigDecimalOrNull()
    val demoText=when{
        info==null->"Загрузка"
        s==null->"Нет связанного ордера"
        settled->"Закрыта · результат сверён"
        phase=="DONE"&&filled?.signum()==0->"Вход не исполнен"
        phase=="DONE"&&verifiedFlat->"Цикл завершён · позиции нет"
        phase=="DONE"->"Цикл завершён · детали не подтверждены"
        phase=="ENTRY_PENDING"->"Ожидает подтверждения"
        open->"Позиция подтверждена Binance"
        filled?.signum()==1->"Вход исполнен · сверка позиции"
        else->"Статус уточняется"
    }
    val virtualText=when{
        info==null->"Загрузка"
        p==null&&entryAudit==VirtualEntryResult.WAITING_RETRY->"Ожидает входа · до 30 с"
        p==null&&entryAudit==VirtualEntryResult.RETRY_EXPIRED->"Вход пропущен · время истекло"
        p==null&&entryAudit==VirtualEntryResult.RETRY_CANCELLED->"Вход не состоялся · отменён"
        p==null&&entryAudit==VirtualEntryResult.SHADOW_OPENED->"Теневой контроль"
        p==null&&info?.qualityDecision?.virtualAllowed==false->"Контроль качества · без капитала"
        p==null->"Не открывалась"
        p.status==PaperStatus.OPEN->"Открыта · симуляция"
        p.status==PaperStatus.UNVERIFIED->"Разрыв данных"
        else->"Закрыта · симуляция"
    }
    HorizontalDivider()
    if(info!=null&&f.open)AmountCalculatorPanel(f,info,liveRules,demoRules,selectedMode)
    Text("Фактическое исполнение · отдельно от расчёта",style=MaterialTheme.typography.titleMedium)
    info?.qualityDecision?.let{d->
        Text("Качество на входе: "+(d.score?.let{it.toString()+"/100"}?:"нет полной оценки"),style=MaterialTheme.typography.titleSmall,color=CoreLightBlue)
        Text("VIRTUAL: "+(if(d.virtualMinimum==0)"без порога" else "от "+d.virtualMinimum+" · "+(if(d.virtualAllowed)"прошёл" else "контроль")),style=MaterialTheme.typography.labelSmall)
        Text("LIVE AUTO: "+(if(d.liveMinimum==0)"без порога" else "от "+d.liveMinimum+" · "+(if(d.liveAllowed)"прошёл" else "не прошёл")),style=MaterialTheme.typography.labelSmall)
    }
    info?.qualityControl?.let{p->
        Text("Контрольная симуляция · "+(when(p.status){PaperStatus.OPEN->"открыта";PaperStatus.CLOSED->"закрыта";PaperStatus.UNVERIFIED->"разрыв данных"})+" · TP "+p.hits+"/"+p.targetCount,style=MaterialTheme.typography.bodySmall,color=CoreLightBlue)
        Text("Контрольный P&L "+price(p.realized)+" USDT · вне баланса",style=MaterialTheme.typography.labelSmall)
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
        Text("VIRTUAL");Text(virtualText,color=if(p?.status==PaperStatus.OPEN)Positive else if(p?.status==PaperStatus.UNVERIFIED)Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
    }
    if(p!=null){
        ExecutionVolume(asset,BigDecimal.valueOf(p.quantity),BigDecimal.valueOf(p.entry),p.leverage,BigDecimal.valueOf(p.remaining),if(p.status==PaperStatus.UNVERIFIED)"Последний известный остаток" else "Остаток")
    }else if(info!=null)Text("Объём исполнения: — · позиции нет",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
        Text("DEMO");Text(demoText,color=if(open&&phase!="DONE")Positive else if(s!=null&&phase!="DONE")Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
    }
    if(s!=null){
        val avg=s.optString("avgPrice").toBigDecimalOrNull()?.takeIf{it.signum()>0}
        val leverage=s.optString("actualLeverage").toIntOrNull()?.takeIf{it>0}
        if(filled?.signum()==1)ExecutionVolume(asset,filled,avg,leverage,if(phase=="DONE"&&verifiedFlat)BigDecimal.ZERO else remaining?.takeIf{fresh&&phase!="DONE"},"Остаток по сверке")
        else {
            val planned=s.optString("qty").toBigDecimalOrNull()
            Text("Объём исполнения: "+(filled?.stripTrailingZeros()?.toPlainString()?: "—")+" "+asset+(planned?.let{" · заявка "+it.stripTrailingZeros().toPlainString()+" "+asset}?: ""),style=MaterialTheme.typography.labelSmall)
        }
    }else if(info!=null)Text("Объём исполнения: — · нет связанного ордера",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    if(p==null&&info!=null&&AccountEnvironment.forForecast(candidate.id)==AccountEnvironment.LIVE){
        val reason=when(entryAudit){
            VirtualEntryResult.OPENED,VirtualEntryResult.ALREADY_OPEN->"Вход зарегистрирован · позиция недоступна"
            VirtualEntryResult.SHADOW_OPENED->"Фильтр: отдельная контрольная симуляция без влияния на баланс"
            VirtualEntryResult.QUALITY_CONTROL_OPENED->"Порог качества не пройден: отдельная контрольная симуляция без влияния на баланс"
            VirtualEntryResult.DISABLED->"Виртуальный автовход выключен"
            VirtualEntryResult.FILTER_SHADOW->"Фильтр направил прогноз в контроль"
            VirtualEntryResult.NO_FRESH_BOOK->"Стакан устарел"
            VirtualEntryResult.NO_RULES_OR_BOOK->"Нет свежего стакана или торговых фильтров Binance"
            VirtualEntryResult.INVALID_FORECAST->"Прогноз не допущен к входу"
            VirtualEntryResult.BOOK_AFTER_TRADE_OR_OLD->"Нет синхронного снимка стакана на момент входа"
            VirtualEntryResult.NO_LEVEL->"Нет цены на нужной стороне стакана"
            VirtualEntryResult.IOC_PRICE->"BID/ASK вне допустимого диапазона входа"
            VirtualEntryResult.UNCERTAIN_POSITION->"Есть позиция с неподтверждённым состоянием"
            VirtualEntryResult.ASSET_BUSY->"Уже есть позиция по активу"
            VirtualEntryResult.POSITION_LIMIT->"Достигнут лимит позиций"
            VirtualEntryResult.DAILY_LOSS->"Достигнут дневной лимит убытка"
            VirtualEntryResult.INSUFFICIENT_BALANCE->"Недостаточно свободных средств"
            VirtualEntryResult.EXCHANGE_MINIMUM->"Объём не проходит фильтры Binance или недостаточна видимая ликвидность"
            VirtualEntryResult.INVALID_QUANTITY->"Недопустимый объём"
            VirtualEntryResult.SHADOW_LIMIT->"Достигнут лимит контрольных позиций"
            VirtualEntryResult.WAITING_RETRY->"Ожидание свежего стакана и допустимой цены · осталось "+(((VirtualEntryWindow.DURATION-(now-(f.enteredAt?:now))).coerceIn(0,VirtualEntryWindow.DURATION)+999)/1000)+" с"
            VirtualEntryResult.FIXED_RISK_LIMIT->"Фиксированная маржа: превышен риск на сделку"
            VirtualEntryResult.FIXED_DAILY_LIMIT->"Фиксированная маржа: превышен остаток дневного лимита"
            VirtualEntryResult.FIXED_LIQUIDITY->"Фиксированная маржа: недостаточно объёма на лучшей цене"
            VirtualEntryResult.FIXED_SYMBOL_LIMIT->"Фиксированная маржа: превышен лимит объёма контракта"
            VirtualEntryResult.NET_RR_TOO_LOW->"Исторический отказ: прежний порог R:R (отменён в новой версии)"
            VirtualEntryResult.TRADE_LOSS_OR_TP1->"Исторический отказ: лимит убытка или прежнее требование покрытия TP1"
            VirtualEntryResult.TRADE_LOSS_LIMIT->"Вход отклонён: расчётный убыток превышает установленный денежный лимит"
            VirtualEntryResult.PORTFOLIO_RISK->"Дневной лимит с учётом резерва открытых позиций"
            VirtualEntryResult.LIQUIDATION_BEFORE_STOP->"По модели ликвидация наступает до SL или на его уровне"
            VirtualEntryResult.RETRY_EXPIRED->"Окно виртуального входа истекло · за 30 с подходящие условия не получены"
            VirtualEntryResult.RETRY_CANCELLED->"Ожидание входа отменено · цель/стоп, разрыв данных или отключение счёта"
            null->"Причина не записана (старый прогноз или попытки входа ещё не было)"
        }
        Text("VIRTUAL · "+reason,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        val budget=info.virtualPreview
        if(budget!=null&&budget.policy.sizing==PositionSizing.FIXED_MARGIN&&entryAudit!=null&&entryAudit !in setOf(VirtualEntryResult.OPENED,VirtualEntryResult.ALREADY_OPEN,VirtualEntryResult.SHADOW_OPENED,VirtualEntryResult.FILTER_SHADOW)){
            FixedMarginDiagnosticPanel(candidate,budget,entryAudit,now)
        }
    }
    if(p!=null){
        val levels=candidate.targets.take(p.targetCount)
        val quantities=levels.indices.map{BigDecimal.valueOf(p.targetQuantity(it))}
        if(quantities.isNotEmpty()&&quantities.all{it.signum()>0}){
            Text("VIRTUAL · сохранённый план фактического входа",style=MaterialTheme.typography.titleSmall)
            TradeEstimatePanel(p.side==Side.LONG,BigDecimal.valueOf(p.entry),BigDecimal.valueOf(candidate.invalidation),quantities,levels.map{BigDecimal.valueOf(it)},BigDecimal.valueOf(p.feeRate))
        }
    }
    if(p?.status==PaperStatus.OPEN)Text("VIRTUAL · SL "+price(virtualProtectiveStop(p,candidate))+" · "+when{p.stopStage>=2->"TP1";p.stopStage>=1->"безубыток";else->"исходный"},style=MaterialTheme.typography.bodySmall)
    if(p!=null){
        VirtualExecutionProgress(p,asset,f.hits,info?.virtualHistory)
        Text("VIRTUAL · исполнено целей "+p.hits+" / "+p.targetCount,style=MaterialTheme.typography.labelSmall)
        if(p.status==PaperStatus.OPEN){
            val currentStop=virtualProtectiveStop(p,candidate)
            val sign=if(p.side==Side.LONG)1 else -1
            val net=p.realized+sign*(currentStop-p.entry)*p.remaining-currentStop*p.remaining*p.feeRate
            Text("VIRTUAL · итог при текущем SL ≈ "+java.math.BigDecimal.valueOf(net).setScale(6,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+" USDT · без будущего funding",color=if(net>=0)Positive else Negative,style=MaterialTheme.typography.bodySmall)

        }
    }
    val live=info?.live?.state
    val liveResult=info?.liveSettlement
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("LIVE");Text(when{
        info==null->"Загрузка"
        live==null->"Нет связанного цикла"
        live.phase==LiveCyclePhase.READY->"Вход не отправлен"
        live.phase==LiveCyclePhase.ENTRY_PENDING->"Сверка входа"
        live.phase==LiveCyclePhase.DONE&&live.filled.signum()==0->"Без исполнения"
        liveResult?.optString("status")=="VERIFIED"->"Результат подтверждён"
        live.phase==LiveCyclePhase.DONE->"Закрыт · сверка результата"
        else->live.phase.name
    },style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
    if(live!=null){
        if(live.filled.signum()>0)ExecutionVolume(asset,live.filled,live.average,live.plan.leverage,if(live.phase==LiveCyclePhase.DONE)BigDecimal.ZERO else null,"Остаток по сверке",plannedLeverage=true)
        else Text("Исполнено: "+live.filled.stripTrailingZeros().toPlainString()+" "+asset+" · план "+live.plan.quantity.stripTrailingZeros().toPlainString()+" "+asset,style=MaterialTheme.typography.labelSmall)
        if(live.phase!=LiveCyclePhase.DONE){
            Text("LIVE · плечо плана "+live.plan.leverage+"× · цели "+live.allocation.size+" из "+live.plan.targets.size,style=MaterialTheme.typography.bodySmall)
            if(live.filled.signum()>0&&live.allocation.isEmpty())Text("Фактический план TP ещё не подтверждён",color=Amber)
            val q=if(live.allocation.isNotEmpty())live.allocation.map{it.qty}else live.plan.quantities
            val prices=if(live.allocation.isNotEmpty())live.allocation.map{it.price}else live.plan.targets

        }
        LiveProgressVisual(live,info?.liveTargets.orEmpty(),now,liveResult)
        if(live.phase!=LiveCyclePhase.DONE)Text("Последний SL "+(live.activePrice?.toPlainString()?:"не подтверждён")+" · ступень "+live.stage+" · "+live.message,style=MaterialTheme.typography.bodySmall)
        if(liveResult?.optString("status")=="VERIFIED"){
            val netLive=liveResult.getString("net").toBigDecimal()
            Text("Чистый LIVE P&L: "+netLive.stripTrailingZeros().toPlainString()+" USDT",color=if(netLive.signum()>0)Positive else if(netLive.signum()<0)Negative else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("P&L "+liveResult.getString("pnl")+" · комиссия "+liveResult.getString("fees")+" · funding "+liveResult.getString("funding")+" USDT",style=MaterialTheme.typography.labelSmall)
        }else if(live.phase==LiveCyclePhase.DONE&&live.filled.signum()>0)Text("LIVE · "+(liveResult?.optString("reason")?.ifBlank{"Ожидается сверка"}?:"Ожидается сверка"),color=Amber,style=MaterialTheme.typography.bodySmall)
    }
    if(live==null&&info!=null)Text("Объём исполнения: — · нет связанного цикла",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    if(s!=null&&phase!="DONE"){
        val slAt=s.optLong("slCheckedAt",0)
        val slFresh=slAt>0&&now-slAt in 0..30_000
        Text("SL: "+when{slFresh&&s.optString("slStatus")=="NEW"->"подтверждён Binance";s.optString("slStatus").isNotEmpty()->"последний статус "+s.optString("slStatus")+" · требуется сверка";else->"не подтверждён"},style=MaterialTheme.typography.bodySmall,color=if(slFresh&&s.optString("slStatus")=="NEW")Positive else Amber)
        val stage=s.optInt("trailStage",if(s.optString("beState")=="ACTIVE")1 else 0)
        val reached=s.optInt("trailReached",0)
        Text("Ступенчатый SL: "+when(stage){2->"TP1 · "+s.optString("activeStopPrice");1->"безубыток · "+s.optString("activeStopPrice",s.optString("bePrice"));else->"исходный SL"},style=MaterialTheme.typography.bodySmall,color=if(stage>0&&slFresh&&s.optString("slStatus")=="NEW")Positive else Amber)
        Text("Достигнутая ступень DEMO: "+if(reached>0)"TP"+reached else "ожидание TP1",style=MaterialTheme.typography.labelSmall)
        if(s.optString("trailPending").isNotBlank())Text("Новый SL ожидает подтверждения Binance",color=Amber,style=MaterialTheme.typography.bodySmall)
        if(s.optString("moveState").isNotBlank())Text("Перенос SL: "+s.optString("moveState")+" · защита требует подтверждения",color=Negative,style=MaterialTheme.typography.bodySmall)
        s.optString("trailMessage").takeIf{it.isNotBlank()}?.let{Text(it,color=Amber,style=MaterialTheme.typography.bodySmall)}
        s.optString("lastError").takeIf{it.isNotBlank()}?.let{Text(it,color=Negative,style=MaterialTheme.typography.bodySmall)}
    }
    if(s!=null){
        DemoGoalEvidence(s,now)
        val plan=s.optJSONArray("plan")
        val avg=s.optString("avgPrice").toBigDecimalOrNull()
        val stop=s.optString("stop").toBigDecimalOrNull()
        val fee=s.optString("feeRate").toBigDecimalOrNull()
        if(phase!="DONE"&&plan!=null&&avg!=null&&stop!=null&&fee!=null){
            val q=(0 until plan.length()).mapNotNull{plan.optJSONObject(it)?.optString("q")?.toBigDecimalOrNull()}
            val prices=(0 until plan.length()).mapNotNull{plan.optJSONObject(it)?.optString("p")?.toBigDecimalOrNull()}
            val levels=s.optJSONArray("targets")
            val labels=prices.map{px->val i=(0 until (levels?.length()?:0)).firstOrNull{k->levels?.optString(k)?.toBigDecimalOrNull()?.compareTo(px)==0};if(i==null)"Цель" else "TP"+(i+1)}

        }
    }
    if(settled&&net!=null)Text("Чистый результат DEMO: "+net.stripTrailingZeros().toPlainString()+" USDT",color=if(net.signum()>0)Positive else if(net.signum()<0)Negative else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.titleMedium)
    else if(phase=="DONE"&&filled?.signum()==1)Text("DEMO: окончательная сверка · "+(settlement?.optString("reason")?.ifBlank{"ожидается"}?:"ожидается"),color=Amber,style=MaterialTheme.typography.bodySmall)
    if(p!=null||s!=null)TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Скрыть исполнение" else "Подробнее об исполнении")}
    if(expanded){
        p?.let{
            Text("VIRTUAL · вход "+price(it.entry)+" USDT · "+it.leverage+"×")
            Text("Объём "+it.quantity+" "+it.asset.removeSuffix("USDT")+" · комиссия "+price(it.fees)+" USDT",style=MaterialTheme.typography.bodySmall)
            Text("Реализованный P&L "+price(it.realized)+" USDT",style=MaterialTheme.typography.bodySmall)
        }
        if(s!=null){
            Text("DEMO · "+s.optString("symbol"),style=MaterialTheme.typography.titleSmall)
            listOf("Статус входа" to "entryStatus","Биржевой ID входа" to "entryOrderId").forEach{(label,key)->val v=s.optString(key);if(v.isNotBlank())TextPlaceholder(label,v)}
            Text("Client ID: "+s.optString("base")+"-e",style=MaterialTheme.typography.labelSmall)
            val avg=s.optString("avgPrice").toBigDecimalOrNull()
            Text("Фактическая цена: "+(avg?.takeIf{it.signum()>0}?.toPlainString()?:"не подтверждена")+" USDT",style=MaterialTheme.typography.bodySmall)
            Text("Исполненный объём: "+(filled?.toPlainString()?:"—")+" "+s.optString("symbol").removeSuffix("USDT"),style=MaterialTheme.typography.bodySmall)
            if(fresh&&phase!="DONE")Text("Остаток: "+(remaining?.toPlainString()?:"—"),style=MaterialTheme.typography.bodySmall)
            Text("Плечо: "+s.optString("actualLeverage").ifBlank{"не получено из API"},style=MaterialTheme.typography.bodySmall)
            if(open&&phase!="DONE"&&s.optString("positionPnl").isNotBlank())Text("Плавающий P&L по последней сверке: "+s.optString("positionPnl")+" USDT",style=MaterialTheme.typography.bodySmall)
            if(settled&&settlement!=null){
                Text("Реализованный P&L: "+settlement.optString("pnl")+" USDT")
                Text("Комиссии: "+settlement.optString("fees")+" USDT")
                Text("Funding: "+settlement.optString("funding")+" USDT")
                Text("Закрытие: "+java.util.Date(settlement.optLong("closed"))+" · исполнений "+settlement.optInt("fills"),style=MaterialTheme.typography.labelSmall)
            }
            val fills=if(settled)emptyList()else info?.fills.orEmpty()
            if(!settled&&fills.isEmpty())Text("Комиссии: ожидается импорт фактических исполнений.",style=MaterialTheme.typography.bodySmall,color=Amber)
            else if(!settled){
                val groups=fills.groupBy{it.commissionAsset}
                groups.forEach{(asset,rows)->Text("Комиссии известных исполнений: "+rows.fold(BigDecimal.ZERO){a,b->a+b.commission.toBigDecimal()}.stripTrailingZeros().toPlainString()+" "+asset,style=MaterialTheme.typography.bodySmall)}
                Text("Реализованный P&L известных исполнений: "+fills.fold(BigDecimal.ZERO){a,b->a+b.pnl.toBigDecimal()}.stripTrailingZeros().toPlainString()+" USDT",style=MaterialTheme.typography.bodySmall)
                Text("Связано исполнений: "+fills.size+". Это не окончательный итог: funding и исполнения без сохранённого ID здесь не включены.",style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
@Composable private fun ExecutionVolume(asset:String,quantity:BigDecimal,entry:BigDecimal?,leverage:Int?,remaining:BigDecimal?,remainingLabel:String,plannedLeverage:Boolean=false){
    fun qty(v:BigDecimal)=v.stripTrailingZeros().toPlainString()
    fun money(v:BigDecimal)=v.setScale(4,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    val nominal=entry?.takeIf{it.signum()>0}?.multiply(quantity)
    val margin=nominal?.let{n->leverage?.takeIf{it>0}?.let{n.divide(BigDecimal(it),8,java.math.RoundingMode.HALF_UP)}}
    Text("Объём входа: "+qty(quantity)+" "+asset+(leverage?.let{" · "+it+"×"+(if(plannedLeverage)" (план)" else "")}?: ""),style=MaterialTheme.typography.bodySmall)
    if(nominal!=null)Text("Номинал входа: "+money(nominal)+" USDT"+(margin?.let{" · маржа ≈ "+money(it)+" USDT"}?: ""),style=MaterialTheme.typography.labelSmall)
    if(remaining!=null)Text(remainingLabel+": "+qty(remaining)+" "+asset,style=MaterialTheme.typography.labelSmall)
}
@Composable private fun TextPlaceholder(label:String,value:String){Text(label+": "+value,style=MaterialTheme.typography.bodySmall)}

@Composable internal fun DemoGoalEvidence(s:JSONObject,now:Long){
    val plan=s.optJSONArray("plan")
    val rows=s.optJSONObject("targetResults")
    val asset=s.optString("symbol").removeSuffix("USDT")
    Text("Цели DEMO · исполнение Binance",style=MaterialTheme.typography.titleSmall)
    for(goal in 0..2){
        val levels=s.optJSONArray("targets")
        val level=levels?.optString(goal)?.toBigDecimalOrNull()
        val index=if(level!=null)(0 until (plan?.length()?:0)).firstOrNull{i->plan?.optJSONObject(i)?.optString("p")?.toBigDecimalOrNull()?.compareTo(level)==0} else TargetObservation.planIndex(goal,plan?.length()?:0)
        val row=index?.let{rows?.optJSONObject(it.toString())}
        val planned=index?.let{plan?.optJSONObject(it)}
        val checked=row?.optLong("checkedAt",0)?:0
        val expected=row?.optString("origQty")?.takeIf{it.isNotBlank()}?:planned?.optString("q")
        val done=row?.optString("filled")
        val evidence=if(plan==null)TargetObservation.OrderEvidence.UNKNOWN else TargetObservation.orderEvidence(index!=null,row?.optString("orderId"),row?.optString("status"),expected,done,checked>0&&now-checked in 0..30_000)
        val message=when(evidence){
            TargetObservation.OrderEvidence.NOT_PLACED->"Не выставлялся"
            TargetObservation.OrderEvidence.UNKNOWN->"Нет подтверждения"
            TargetObservation.OrderEvidence.OPEN->"Открыт · не исполнен"
            TargetObservation.OrderEvidence.PARTIAL->"Частично исполнен"
            TargetObservation.OrderEvidence.FILLED->"Исполнен ✓"
            TargetObservation.OrderEvidence.TERMINAL->"Завершён · "+row?.optString("status").orEmpty()
            TargetObservation.OrderEvidence.STALE->"Снимок устарел · "+row?.optString("status").orEmpty()
            TargetObservation.OrderEvidence.INCONSISTENT->"Расхождение данных · сверка"
        }
        val ink=when(evidence){
            TargetObservation.OrderEvidence.FILLED->Positive
            TargetObservation.OrderEvidence.OPEN->MaterialTheme.colorScheme.onSurface
            TargetObservation.OrderEvidence.NOT_PLACED->MaterialTheme.colorScheme.onSurfaceVariant
            else->Amber
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("TP"+(goal+1),style=MaterialTheme.typography.bodyMedium)
            Text(message,color=ink,style=MaterialTheme.typography.bodySmall)
        }
        if(index!=null){
            val price=row?.optString("price")?.takeIf{it.isNotBlank()}?:planned?.optString("p")
            Text("Уровень "+(price?:"—")+" · исполнено "+(done?.takeIf{it.isNotBlank()}?:"—")+" / "+(expected?:"—")+" "+asset+" · "+(row?.optString("source")?.ifBlank{"REST"}?:"—"),style=MaterialTheme.typography.labelSmall)
        }
    }
    if(plan!=null)Text("Целей в плане: "+plan.length(),style=MaterialTheme.typography.labelSmall)
    Text("Касание цены и перенос SL не являются исполнением ордера.",style=MaterialTheme.typography.labelSmall)
}


@Composable private fun FixedMarginDiagnosticPanel(c:Candidate,b:VirtualChartBudget,reason:VirtualEntryResult,now:Long){
    val p=b.policy
    val d=FixedMarginDiagnostics.calculate(c.referencePrice,c.invalidation,0.0005,p,b.account,b.dailyNet)?:return
    fun value(v:Double,scale:Int=2,round:java.math.RoundingMode=java.math.RoundingMode.HALF_UP)=BigDecimal.valueOf(v).setScale(scale,round).toPlainString()
    fun usd(v:Double)=value(v)+" USDT"
    fun upper(v:Double)=value(v,2,java.math.RoundingMode.CEILING)
    fun lower(v:Double)=value(v,2,java.math.RoundingMode.FLOOR)
    val stale=b.checkedAt<=0||now-b.checkedAt !in 0..10_000L
    var details by remember(c.id){mutableStateOf(false)}
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text("VIRTUAL · расчёт условий входа",style=MaterialTheme.typography.titleMedium)
            Text(if(stale)"Последний снимок настроек · устарел" else "Оценка по текущим настройкам и балансу",color=if(stale)Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)
            Text("Цена прогноза "+price(c.referencePrice)+" · SL "+price(c.invalidation)+" · "+p.leverage+"×",style=MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                MetricTile("Маржа",usd(p.maxNotional),Modifier.weight(1f))
                MetricTile("Номинал",usd(d.nominal),Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                MetricTile("Убыток при SL",usd(d.lossAtStop),Modifier.weight(1f))
                MetricTile("Лимит риска",usd(d.riskBudget),Modifier.weight(1f))
            }
            Text("Дневной остаток: "+usd(d.dailyRemaining)+" · свободно: "+usd(b.account.available),style=MaterialTheme.typography.bodySmall)
            Text("Свободных средств требуется ≥ "+upper(d.freeRequired)+" USDT",style=MaterialTheme.typography.bodySmall)
            Text(if(d.blockers.isEmpty())"Расчётные бюджетные лимиты соблюдены" else "Сейчас не проходят: "+d.blockers.joinToString(),color=if(d.blockers.isEmpty())Positive else Amber,style=MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Границы при сохранении лимитов",style=MaterialTheme.typography.titleSmall)
            Text(if(d.maximumMargin>=1.0)"Маржа не выше "+lower(d.maximumMargin)+" USDT при "+p.leverage+"×" else "При этом плече нет допустимой маржи от 1 USDT",color=Amber,style=MaterialTheme.typography.bodyMedium)
            Text(if(d.maximumLeverage>0)"Плечо по бюджетным ограничениям: не выше "+d.maximumLeverage+"× при марже "+usd(p.maxNotional) else "При этой марже нет допустимого плеча от 1×",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={details=!details}){Text(if(details)"Скрыть подробности" else "Все расчётные пороги")}
            if(details){
                Text("Предельная маржа по риску: "+lower(d.marginByRisk)+" USDT",style=MaterialTheme.typography.bodySmall)
                Text("По дневному остатку: "+lower(d.marginByDaily)+" USDT",style=MaterialTheme.typography.bodySmall)
                Text("По свободным средствам: "+lower(d.marginByFunds)+" USDT",style=MaterialTheme.typography.bodySmall)
                Text("Для запрошенного размера: риск ≥ "+(d.requiredRiskPercent?.let{upper(it)+"%"}?:"—")+"; баланс ≥ "+upper(d.requiredBalance)+" USDT при текущем проценте риска.",style=MaterialTheme.typography.bodySmall)
                Text("Дневной лимит для этого размера ≥ "+upper(d.requiredDailyLimit)+" USDT с учётом закрытого P&L за UTC.",style=MaterialTheme.typography.bodySmall)
                Text("Расчётный объём "+value(d.quantity,8)+" "+c.key.asset.removeSuffix("USDT")+"; комиссия входа ≈ "+usd(d.entryFee),style=MaterialTheme.typography.bodySmall)
                Text("Открытые позиции: "+b.account.open+" / "+p.maxPositions+"; неподтверждённые: "+b.account.uncertain,style=MaterialTheme.typography.bodySmall)
            }
            val extra=when(reason){
                VirtualEntryResult.FIXED_LIQUIDITY->"Первоначальный отказ: недостаточная глубина. Нужен свежий стакан."
                VirtualEntryResult.FIXED_SYMBOL_LIMIT,VirtualEntryResult.EXCHANGE_MINIMUM->"Первоначальный отказ: фильтры контракта или объём. Нужна новая сверка фильтров и TP."
                VirtualEntryResult.ASSET_BUSY->"Первоначальный отказ: уже есть позиция по активу."
                VirtualEntryResult.DISABLED->"Первоначальный отказ: автовход выключен."
                VirtualEntryResult.POSITION_LIMIT->"Первоначальный отказ: лимит позиций."
                VirtualEntryResult.UNCERTAIN_POSITION->"Первоначальный отказ: неподтверждённая позиция."
                VirtualEntryResult.NO_FRESH_BOOK,VirtualEntryResult.NO_RULES_OR_BOOK,VirtualEntryResult.BOOK_AFTER_TRADE_OR_OLD,VirtualEntryResult.NO_LEVEL,VirtualEntryResult.IOC_PRICE,VirtualEntryResult.RETRY_EXPIRED,VirtualEntryResult.RETRY_CANCELLED->"Изменение суммы не восстанавливает пропущенный вход или свежесть рынка."
                else->null
            }
            extra?.let{Text(it,color=Amber,style=MaterialTheme.typography.labelSmall)}
            Text("Это новые предварительные расчёты, не параметры прошлой попытки. Шаг объёма, стакан, ликвидация, комиссии, funding и проскальзывание могут изменить результат. Настройки не изменяются; повторный вход не отправляется.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}


@Composable private fun AmountCalculatorPanel(f:TrackedForecast,info:ForecastExecution,liveRules:VirtualSymbolRules?,demoRules:VirtualSymbolRules?,selectedMode:String?){
    val c=f.candidate
    val isDemo=AccountEnvironment.forForecast(c.id)==AccountEnvironment.DEMO
    val modes=if(isDemo)listOf("DEMO") else listOf("VIRTUAL","DEMO","LIVE")
    var localSource by remember(c.id){mutableStateOf(modes.first())}
    val source=selectedMode?:localSource
    val policy=when(source){"DEMO"->info.demoPolicy;"LIVE"->info.livePolicy;else->info.virtualPreview?.policy}
    val rules=if(source=="DEMO"&&isDemo)demoRules else if(source=="DEMO")demoRules else liveRules
    val asset=c.key.asset.removeSuffix("USDT")
    val fee=BigDecimal("0.0005")
    fun fmt(v:BigDecimal,scale:Int=6)=v.setScale(scale,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    fun d(v:Double)=BigDecimal.valueOf(v)
    val preview=remember(c,policy,rules){policy?.let{runCatching{AmountCalculator.preview(c,it,rules,fee)}.getOrNull()}}
    TradeVisualCard("Калькулятор сделки"){
        if(selectedMode==null&&modes.size>1)CoreSegments(modes,source){localSource=it}
        if(policy==null){Text("Нет сохранённых параметров "+source,style=MaterialTheme.typography.bodySmall);return@TradeVisualCard}
        if(!policy.sizing.exact){Text("В настройках "+source+" выбран расчёт по риску. Для заданной суммы выберите «По сумме».",style=MaterialTheme.typography.bodySmall);return@TradeVisualCard}
        Text(source+" · предварительный план",style=MaterialTheme.typography.labelSmall)
        if((source=="VIRTUAL"&&info.paper!=null)||(source=="DEMO"&&info.demo!=null)||(source=="LIVE"&&info.live!=null))Text("Фактическое исполнение — ниже.",color=Amber,style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TradeMetric("Сумма входа",fmt(d(policy.maxNotional))+" $",Modifier.weight(1f))
            TradeMetric("Плечо",policy.leverage.toString()+"×",Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TradeMetric("Размер позиции",preview?.let{fmt(it.nominal)+" $"}?:"—",Modifier.weight(1f))
            TradeMetric("Цена входа",preview?.let{fmt(it.entry,8)}?:"—",Modifier.weight(1f))
        }
        val plan=preview
        if(plan==null){Text("Нет допустимого объёма или плана TP.",color=Amber);return@TradeVisualCard}
        Text("Объём: "+fmt(plan.quantity,12)+" "+asset,style=MaterialTheme.typography.titleMedium)
        CompactTradeResult(plan.estimate,plan.stop,plan.quantity,asset)
        val refusal=TradeBudget.refusal(plan.estimate,policy)
        if(refusal!=null)Text(refusal,color=Negative)
        if(source!="VIRTUAL"&&d(policy.maxNotional)*BigDecimal(policy.leverage)>BigDecimal("1000"))Text("Номинал превышает предел 1000 USDT.",color=Amber)
        if(policy.leverage>1&&liquidationReached(plan.entry.toDouble(),policy.leverage,c.key.side,fee.toDouble(),plan.stop.toDouble()))Text("По модели ликвидация возможна раньше SL.",color=Amber)
        var details by remember(c.id,source){mutableStateOf(false)}
        TextButton(onClick={details=!details}){Text(if(details)"Скрыть расчёт входа" else "Расчёт входа и комиссии")}
        if(details){
            Text("Маржа ≈ "+fmt(plan.margin)+" · комиссия входа ≈ "+fmt(plan.entryFee)+" USDT")
            Text("Необходимо ≈ "+fmt(plan.margin+plan.entryFee)+" USDT")
            Text(if(plan.filtersChecked)"С учётом публичных фильтров" else "Без подтверждённых фильтров контракта",style=MaterialTheme.typography.labelSmall)
            Text("Комиссия модели 0,05% за сторону. Без funding и проскальзывания.",style=MaterialTheme.typography.labelSmall)
        }

    }
}


@Composable internal fun VirtualExecutionProgress(p:PaperPosition,asset:String,forecastHits:Int,history:VirtualExecutionHistory?){
    fun fmt(n:Double)=BigDecimal.valueOf(n).setScale(8,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    TradeVisualCard("Ход сделки VIRTUAL"){
        Text("Вход исполнен: "+fmt(p.quantity)+" "+asset,style=MaterialTheme.typography.bodySmall,color=Positive)
        val book=BookExecution.usesBook(p.id)
        if(forecastHits.coerceAtMost(p.targetCount)>p.hits){
            Text("Рынок достиг TP "+forecastHits.coerceAtMost(p.targetCount)+"/"+p.targetCount+" · VIRTUAL исполнено "+p.hits+"/"+p.targetCount,color=Amber,style=MaterialTheme.typography.titleSmall)
            Text("Достижение цены прогноза не подтверждает исполнение объёма. Ниже — сохранённый журнал модели.",style=MaterialTheme.typography.labelSmall)
        }
        for(i in 0 until p.targetCount){
            val planned=p.targetQuantity(i)
            if(planned<=0)continue
            val complete=i<p.hits
            val recorded=history?.fills?.filter{it.kind=="TP"+(i+1)}?.sumOf{it.quantity}
            val partial=if(complete)planned else recorded?.coerceIn(0.0,planned)?:if(book&&p.status==PaperStatus.OPEN)BookExecution.trancheFilled(p,i)else 0.0
            val label=when{
                complete->"Исполнен"
                p.status==PaperStatus.UNVERIFIED->"Требуется сверка"
                partial>0->"Частично исполнен"
                p.status==PaperStatus.CLOSED->"Не исполнен полностью"
                else->"Ожидает"
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("TP"+(i+1)+" · "+fmt(planned)+" "+asset,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                Text(label,color=if(complete)Positive else if(partial>0||p.status==PaperStatus.UNVERIFIED)Amber else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)
            }
            LinearProgressIndicator(progress={if(complete)1f else (partial/planned).coerceIn(0.0,1.0).toFloat()},modifier=Modifier.fillMaxWidth())
            if(partial>0)Text("Исполнено "+fmt(partial)+" "+asset,style=MaterialTheme.typography.labelSmall)
        }
        Text("Остаток: "+fmt(p.remaining)+" "+asset,style=MaterialTheme.typography.bodySmall)
        Text("Реализованный P&L: "+fmt(p.realized)+" USDT",color=if(p.realized>=0)Positive else Negative,style=MaterialTheme.typography.bodyMedium)
        Text("Комиссии: "+fmt(p.fees)+" USDT · уже учтены в P&L",style=MaterialTheme.typography.bodySmall)
        if(book){
            val fills=history?.fills.orEmpty()
            if(fills.isNotEmpty()){
                HorizontalDivider(color=CoreBorder)
                Text("Журнал исполнений · модель стакана",style=MaterialTheme.typography.titleSmall)
                val sign=if(p.side==Side.LONG)1 else -1
                val fmtTime=java.text.SimpleDateFormat("dd.MM HH:mm:ss.SSS",java.util.Locale.getDefault())
                fills.forEach{fill->
                    val net=if(fill.kind=="ENTRY")-fill.fee else sign*(fill.price-p.entry)*fill.quantity-fill.fee
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(fill.kind+" · "+fmt(fill.quantity)+" "+asset,style=MaterialTheme.typography.labelMedium);Text(fmt(net)+" $",color=if(net>=0)Positive else Negative,style=MaterialTheme.typography.labelMedium)}
                    Text("Цена "+fmt(fill.price)+" · комиссия "+fmt(fill.fee)+" $ · "+fmtTime.format(java.util.Date(fill.time)),style=MaterialTheme.typography.labelSmall)
                }
                val sum=VirtualFundingMath.executionNet(p,fills)
                val total=history?.let{VirtualFundingMath.reconciledNet(p,it)}?:sum
                Text("Итого по исполнениям: "+fmt(sum)+" USDT",style=MaterialTheme.typography.titleSmall,color=if(sum>=0)Positive else Negative)
                if(kotlin.math.abs(total-p.realized)>1e-7)Text("P&L исполнений отличается от сохранённого результата; требуется сверка.",color=Amber,style=MaterialTheme.typography.labelSmall)
                if(history?.state=="VERIFIED")Text("Funding: "+fmt(history.funding?:0.0)+" USDT · сверено",style=MaterialTheme.typography.labelSmall)
                else if(history?.state=="PENDING")Text("Funding: "+history.reason,color=Amber,style=MaterialTheme.typography.labelSmall)
                else if(history?.state=="UNVERIFIED")Text("Funding не подтверждён: "+history.reason,color=Amber,style=MaterialTheme.typography.labelSmall)
                if(history?.state=="VERIFIED")Text("Чистый итог с Funding: "+fmt(total)+" USDT",style=MaterialTheme.typography.titleSmall,color=if(total>=0)Positive else Negative)
                else if(p.status==PaperStatus.CLOSED)Text("Предварительный итог; окончательный Funding не подтверждён.",style=MaterialTheme.typography.labelSmall,color=Amber)
            }else Text("Журнал исполнений недоступен · исторический результат не пересчитывается без доказательств.",style=MaterialTheme.typography.labelSmall,color=Amber)
        }
        if(p.status==PaperStatus.CLOSED)Text("Закрыта · "+(p.closeReason?:"причина не записана"),style=MaterialTheme.typography.labelSmall)
        if(p.status==PaperStatus.UNVERIFIED)Text(if(p.closeReason=="GAP_RECOVERY")"Пропуск стакана: сохранён известный остаток. Новые исполнения наблюдаются; пропущенный интервал не восстановлен." else "Последнее известное состояние, не окончательный результат.",color=Amber,style=MaterialTheme.typography.labelSmall)
        if(p.status==PaperStatus.CLOSED&&p.closeReason?.startsWith("BOOK_RECOVERY_")==true)Text("Неполное наблюдение / восстановление выхода. Не используется как подтверждённый опыт стратегии.",color=Amber,style=MaterialTheme.typography.labelSmall)
    }
}
