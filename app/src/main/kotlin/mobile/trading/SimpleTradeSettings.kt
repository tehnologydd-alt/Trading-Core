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
    TradingCard("Параметры сделки","layers"){
        if(stale)Text("Баланс устарел",color=Amber)
        wallet()
        OutlinedTextField(amount,onAmount,label={Text("Сумма входа · USDT")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy,isError=tradeInput(amount,1.0)==null,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
        CoreSegments(listOf("5","10","20","50"),tradeInput(amount,1.0)?.let{tradeNumber(it)}?:"",listOf("5 $","10 $","20 $","50 $"),enabled=!busy){onAmount(it)}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Кредитное плечо",style=MaterialTheme.typography.titleMedium);Text(p.leverage.toString()+"×",style=MaterialTheme.typography.headlineMedium,color=CoreLightBlue)}
        Slider(p.leverage.toFloat(),{onPolicy(p.copy(leverage=kotlin.math.round(it).toInt().coerceIn(1,MAX_TRADING_LEVERAGE)))},valueRange=1f..MAX_TRADING_LEVERAGE.toFloat(),enabled=!busy)
        val quick=listOf(5,10,20,50,75).filter{it<=MAX_TRADING_LEVERAGE}
        CoreSegments(quick.map{it.toString()},p.leverage.toString(),quick.map{it.toString()+"×"},enabled=!busy){onPolicy(p.copy(leverage=it.toInt()))}
        HorizontalDivider(color=CoreBorder)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradingValue("Маржа",tradeInput(amount,1.0)?.let{tradeMoney(it)+" $"}?:"—",Modifier.weight(1f))
            TradingValue("Размер позиции",tradeInput(amount,1.0)?.let{tradeMoney(it*p.leverage)+" $"}?:"—",Modifier.weight(1f),CoreLightBlue)
        }
        val m=tradeInput(amount,1.0)
        if(m!=null){
            val cap=CapitalCalculator.preview(BigDecimal.valueOf(m),p.leverage,balance,available,mode!="VIRTUAL")
            if(cap.nominalCapExceeded)Text("Номинал превышает лимит 1000 USDT",color=Amber)
            if(available!=null&&available<cap.minimumAvailable)Text("Недостаточно свободных средств с комиссией",color=Amber)
        }
    }
    TradingCard("Управление риском","wallet"){
        OutlinedTextField(loss,onLoss,label={Text("Максимальный расчётный убыток · USDT")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy,isError=tradeInput(loss,0.01)==null,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("Доля от капитала",style=MaterialTheme.typography.labelMedium)
            val percent=tradeInput(loss,0.01)?.let{v->balance?.toDouble()?.takeIf{it>0}?.let{v/it*100}}
            Text(percent?.let{tradeMoney(it)+"%"}?:"—",color=Negative,style=MaterialTheme.typography.titleMedium)
        }
        TradeProtectionDetails(p,busy,onPolicy,mode!="VIRTUAL")
        Text("Лимиты расчётные. Фактический результат зависит от исполнения.",style=MaterialTheme.typography.labelSmall)
    }
    TradingCard("Цели и сопровождение","target"){
        Text("Количество тейк-профитов",style=MaterialTheme.typography.labelMedium)
        CoreSegments(listOf("1","2","3","0"),p.targetCount.toString(),listOf("1 TP","2 TP","3 TP","Авто"),enabled=!busy){onPolicy(p.copy(targetCount=it.toInt()))}
        Text(if(p.targetCount==0)"Автоматический подбор целей" else "Выбрано целей: "+p.targetCount,style=MaterialTheme.typography.labelSmall)
        for(i in 1..(if(p.targetCount==0)3 else p.targetCount)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("TP"+i,color=Positive);Text("Расчёт по прогнозу",style=MaterialTheme.typography.labelMedium)}
        }
        HorizontalDivider(color=CoreBorder)
        Text("✓ После TP1 · безубыток",color=Positive)
        Text("✓ После TP2 · SL на TP1",color=Positive)
        Text("Распределение объёма рассчитывается действующим калькулятором.",style=MaterialTheme.typography.labelSmall)
    }
}
@Composable internal fun TradeProtectionDetails(p:RiskPolicy,busy:Boolean,onPolicy:(RiskPolicy)->Unit,exchange:Boolean){
    HorizontalDivider(color=CoreBorder)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Дневной лимит убытка");Text(tradeNumber(p.dailyLoss)+" $",color=Negative)}
    Slider(p.dailyLoss.toFloat().coerceIn(1f,200f),{onPolicy(p.copy(dailyLoss=it.toDouble()))},valueRange=1f..200f,enabled=!busy)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Максимум позиций");Text(p.maxPositions.toString(),color=CoreLightBlue)}
    val max=if(exchange)3 else 20
    Slider(p.maxPositions.toFloat().coerceIn(1f,max.toFloat()),{onPolicy(p.copy(maxPositions=kotlin.math.round(it).toInt().coerceIn(1,max)))},valueRange=1f..max.toFloat(),enabled=!busy)
}
