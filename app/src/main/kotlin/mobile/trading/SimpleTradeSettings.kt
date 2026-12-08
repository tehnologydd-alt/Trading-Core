package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import core.*
import java.math.BigDecimal

internal fun tradeNumber(v:Double)=BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
internal fun tradeInput(s:String,min:Double)=s.trim().replace(',','.').toDoubleOrNull()?.takeIf{it.isFinite()&&it in min..1000000.0}
@Composable internal fun SimpleTradeSettings(mode:String,p:RiskPolicy,amount:String,loss:String,balance:BigDecimal?,available:BigDecimal?,stale:Boolean,busy:Boolean,onAmount:(String)->Unit,onLoss:(String)->Unit,onPolicy:(RiskPolicy)->Unit,wallet:@Composable ()->Unit={}){
    TradeVisualCard("Настройки торговли"){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Торговый режим");Text(mode,color=MaterialTheme.colorScheme.primary)}
        TradeMetric("Капитал",balance?.setScale(2,java.math.RoundingMode.HALF_UP)?.toPlainString()?.plus(" USDT")?:"—",Modifier.fillMaxWidth())
        if(stale)Text("Баланс устарел",color=Amber)
        wallet()
        OutlinedTextField(amount,onAmount,label={Text("Сумма входа, USDT")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy,isError=tradeInput(amount,1.0)==null,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Плечо",style=MaterialTheme.typography.titleMedium);Text("×"+p.leverage,style=MaterialTheme.typography.headlineMedium,color=MaterialTheme.colorScheme.primary)}
        Slider(p.leverage.toFloat(),{onPolicy(p.copy(leverage=kotlin.math.round(it).toInt().coerceIn(1,MAX_TRADING_LEVERAGE)))},valueRange=1f..MAX_TRADING_LEVERAGE.toFloat(),enabled=!busy)
        OutlinedTextField(loss,onLoss,label={Text("Максимальный расчётный убыток, USDT")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy,isError=tradeInput(loss,0.01)==null,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
        Text("Количество тейк-профитов")
        CoreSegments(listOf("1","2","3","0"),p.targetCount.toString(),listOf("1 TP","2 TP","3 TP","Авто"),enabled=!busy){onPolicy(p.copy(targetCount=it.toInt()))}
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TradeMetric("Размер позиции",tradeInput(amount,1.0)?.let{tradeNumber(it*p.leverage)+" $"}?:"—",Modifier.weight(1f))
            TradeMetric("Лимит убытка",tradeInput(loss,0.01)?.let{tradeNumber(it)+" $"}?:"—",Modifier.weight(1f))
        }
        Text("✓ Автоматический расчёт TP и SL",color=Positive)
        Text("✓ Автоматическая ступенчатая защита",color=Positive)
        val m=tradeInput(amount,1.0)
        if(m!=null){
            val cap=CapitalCalculator.preview(BigDecimal.valueOf(m),p.leverage,balance,available,mode!="VIRTUAL")
            if(cap.nominalCapExceeded)Text("Номинал превышает лимит 1000 USDT",color=Amber)
            if(available!=null&&available<cap.minimumAvailable)Text("Недостаточно свободных средств с комиссией",color=Amber)
        }
        Text("Лимит расчётный, не гарантия цены исполнения SL.",style=MaterialTheme.typography.labelSmall)
    }
}
@Composable internal fun TradeProtectionDetails(p:RiskPolicy,busy:Boolean,onPolicy:(RiskPolicy)->Unit,exchange:Boolean){
    var expanded by remember{mutableStateOf(false)}
    OutlinedButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth()){Text(if(expanded)"Скрыть подробности" else "Дополнительная защита")}
    if(expanded)TradeVisualCard("Дополнительная защита"){
        Text("Минимальное R:R")
        CoreSegments(listOf("1.5","2","3","5"),tradeNumber(p.minNetRR),enabled=!busy){onPolicy(p.copy(minNetRR=it.toDouble()))}
        Text("Дневной лимит: "+tradeNumber(p.dailyLoss)+" USDT")
        Slider(p.dailyLoss.toFloat().coerceIn(1f,200f),{onPolicy(p.copy(dailyLoss=it.toDouble()))},valueRange=1f..200f,enabled=!busy)
        Text("Одновременные позиции: "+p.maxPositions)
        val max=if(exchange)3 else 20
        Slider(p.maxPositions.toFloat().coerceIn(1f,max.toFloat()),{onPolicy(p.copy(maxPositions=kotlin.math.round(it).toInt().coerceIn(1,max)))},valueRange=1f..max.toFloat(),enabled=!busy)
        Text("TP1 должен покрывать исходный расчётный убыток. Если план не соответствует лимитам, новый вход отклоняется. Существующие сделки не пересчитываются.",style=MaterialTheme.typography.labelSmall)
    }
}
