package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun RiskPanel(manager: PaperManager) {
    var draft by remember { mutableStateOf<RiskPolicy?>(null) }
    var saved by remember { mutableStateOf<RiskPolicy?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var amountText by remember { mutableStateOf("") }
    fun exact(v:Double)=java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
    val amountValid=amountText.replace(',','.').toDoubleOrNull()?.let{it.isFinite()&&it in 1.0..1000000.0}==true
    val scope=rememberCoroutineScope()
    LaunchedEffect(manager) { try { val p=withContext(Dispatchers.IO){manager.risk()}; draft=p; saved=p;amountText=exact(p.maxNotional) } catch(e:kotlinx.coroutines.CancellationException){throw e} catch(e:Exception){error=e.message?:"Ошибка чтения"} }
    Text("Управление риском · Virtual",style=MaterialTheme.typography.titleLarge)
    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    draft?.let { p ->
        TradeVisualCard("Торговое плечо"){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Выбрано",style=MaterialTheme.typography.bodyMedium);Text("×"+p.leverage,style=MaterialTheme.typography.headlineLarge,color=MaterialTheme.colorScheme.primary)}
            Slider(p.leverage.toFloat(),{draft=p.copy(leverage=it.toInt().coerceIn(1,MAX_TRADING_LEVERAGE))},valueRange=1f..MAX_TRADING_LEVERAGE.toFloat(),steps=0,enabled=!busy)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("1×");Text(MAX_TRADING_LEVERAGE.toString()+"×")}
        }
        TradeVisualCard("Количество тейк-профитов"){
            CoreSegments(listOf("0","1","2","3"),p.targetCount.toString(),listOf("Авто","1 TP","2 TP","3 TP"),enabled=!busy){draft=p.copy(targetCount=it.toInt())}
        }
        TradeVisualCard("Размер позиции"){
            CoreSegments(listOf("RISK","FIXED_MARGIN"),p.sizing.name,listOf("По риску","Фикс. маржа"),enabled=!busy){draft=p.copy(sizing=PositionSizing.valueOf(it))}
            Text(if(p.sizing==PositionSizing.FIXED_MARGIN)"Заданная маржа на вход. При превышении лимитов вход отклоняется, а не уменьшается." else "Маржа рассчитывается автоматически по риску.",style=MaterialTheme.typography.bodySmall)
        }
        TradeVisualCard("Параметры позиции"){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                MetricTile(if(p.sizing==PositionSizing.FIXED_MARGIN)"Маржа на вход" else "Макс. маржа",price(p.maxNotional),Modifier.weight(1f))
                MetricTile("Лимит номинала",price(p.maxNotional*p.leverage),Modifier.weight(1f))
            }
            Text((if(p.sizing==PositionSizing.FIXED_MARGIN)"Фиксированная маржа: " else "Максимальная маржа: ")+price(p.maxNotional)+" USDT")
            Text("Предельный номинал до ограничений риска: ${price(p.maxNotional*p.leverage)} USDT",style=MaterialTheme.typography.bodySmall)
            Slider(p.maxNotional.toFloat().coerceIn(1f,1000f),{val v=kotlin.math.round(it).toDouble().coerceAtLeast(1.0);draft=p.copy(maxNotional=v);amountText=exact(v)},valueRange=1f..1000f,enabled=!busy)
            OutlinedTextField(value=amountText,onValueChange={v->amountText=v;v.replace(',','.').toDoubleOrNull()?.takeIf{it.isFinite()&&it in 1.0..1000000.0}?.let{draft=p.copy(maxNotional=it)}},label={Text("Точная сумма, USDT")},isError=!amountValid,singleLine=true,keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Decimal),enabled=!busy,modifier=Modifier.fillMaxWidth())
            Text("Риск на вход: ${String.format(java.util.Locale.US,"%.1f",p.riskPercent)}%")
            Slider(p.riskPercent.toFloat().coerceIn(0.1f,5f),{draft=p.copy(riskPercent=it.toDouble())},valueRange=0.1f..5f,enabled=!busy)
            Text("Лимит закрытого убытка UTC: ${p.dailyLoss.toInt()} USDT")
            Slider(p.dailyLoss.toFloat(),{draft=p.copy(dailyLoss=it.toDouble())},valueRange=5f..200f,enabled=!busy)
            Text("Макс. позиций: ${p.maxPositions}")
            Slider(p.maxPositions.toFloat(),{draft=p.copy(maxPositions=it.toInt().coerceIn(1,10))},valueRange=1f..10f,steps=8,enabled=!busy)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { Text("Ступенчатая защита"); Text("ВКЛ",color=Positive) }
            Text("TP1 → безубыток; TP2 → SL на TP1; TP3 → закрытие остатка.",style=MaterialTheme.typography.bodySmall)
            Text("Настройки для новых виртуальных позиций. Плечо фиксируется при входе. Ликвидация моделируется по упрощённой изолированной марже (0,5% поддерживающей маржи), без биржевых уровней и funding. Лимит убытка по закрытым сделкам, не по плавающему P&L. Цена стопа не гарантируется.",style=MaterialTheme.typography.bodySmall)
            Button(onClick={busy=true;scope.launch {try {withContext(Dispatchers.IO){manager.configureRisk(p)};saved=p;error=null} catch(e:kotlinx.coroutines.CancellationException){throw e} catch(e:Exception){error=e.message?:"Ошибка сохранения"} finally{busy=false}}},enabled=!busy&&amountValid&&p!=saved){Text("Сохранить риск")}
        }
    }
}
